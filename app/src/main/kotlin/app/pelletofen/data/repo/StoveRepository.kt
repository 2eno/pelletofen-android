package app.pelletofen.data.repo

import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.CommandPlanner
import app.pelletofen.core.command.CommandRejected
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.register.RegisterMap
import app.pelletofen.core.register.RegisterMapParser
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.safety.EepromBudget
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.db.DeviceEntity
import app.pelletofen.data.db.EepromWriteEntity
import app.pelletofen.data.db.LastReadingEntity
import app.pelletofen.data.db.RegisterMapEntity
import app.pelletofen.data.db.isMapValid
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.di.ApplicationScope
import app.pelletofen.util.DebugLog
import app.pelletofen.util.Redactor
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * Single source of truth for stoves, readings and commands.
 *
 * All backend calls are serialized by one mutex, and concurrent refresh requests for the same
 * stove share one read (no double polling). Every write goes through [CommandPlanner], so only
 * writable registers within set_min..set_max are ever sent.
 */
@Singleton
class StoveRepository @Inject constructor(
    private val backends: BackendProvider,
    private val settings: SettingsRepository,
    private val db: AppDatabase,
    private val clock: Clock,
    @ApplicationScope private val scope: CoroutineScope,
    private val listeners: Set<@JvmSuppressWildcards ReadingListener>,
    private val log: DebugLog,
    private val timing: RepositoryTiming,
) {
    private val _state = MutableStateFlow(StoveUiState())
    val state: StoveUiState get() = _state.value
    val uiState: StateFlow<StoveUiState> = _state.asStateFlow()

    private val backendMutex = Mutex()

    /** Serializes reading the device list from the database and publishing it (no stale overwrite). */
    private val localMutex = Mutex()
    private var devicesInFlight: Deferred<List<StoveDevice>>? = null
    private val inFlight = HashMap<String, Deferred<StoveView>>()
    private val maps = java.util.concurrent.ConcurrentHashMap<String, CachedMap>()
    private val views = java.util.concurrent.ConcurrentHashMap<String, StoveView>()
    private val commandIds = AtomicLong()
    private var confirmJob: Job? = null
    private val json = Json

    init {
        scope.launch {
            settings.settings.map { it.demoMode to it.language }.distinctUntilChanged().collect { (_, language) ->
                _state.update { it.copy(language = language) }
                reloadLocal()
            }
        }
    }

    /** Loads devices, register maps and last readings from the local database. */
    suspend fun reloadLocal() = localMutex.withLock {
        val s = settings.current()
        val session = backends.session()
        val devices = db.devices().all(demo = s.demoMode).map { it.toDevice() }
        val selected = devices.firstOrNull { it.key == s.selectedDeviceKey } ?: devices.firstOrNull()
        _state.update {
            it.copy(session = session, devices = devices, selectedKey = selected?.key, error = null, command = null)
        }
        selected?.let { restoreCached(it) }
        if (devices.isEmpty() && session != Session.LoggedOut) {
            scope.launch { runCatching { loadDevices() } }
        }
    }

    private suspend fun restoreCached(device: StoveDevice) {
        val map = cachedMap(device) ?: run {
            publish(device.key)
            return
        }
        val last = db.cache().lastReading(device.key)
        if (last != null && lastView(device.key) == null) {
            val raw: Map<Int, Long> = runCatching { json.decodeFromString<Map<Int, Long>>(last.rawJson) }.getOrDefault(emptyMap())
            views[device.key] = StoveView(StoveReading(map, raw, Instant.ofEpochMilli(last.timestamp)), state.language)
        }
        publish(device.key)
    }

    private suspend fun cachedMap(device: StoveDevice): RegisterMap? {
        maps[device.key]?.takeIf { it.isValidFor(device) }?.let { return it.map }
        val entity = db.cache().registerMap(device.key) ?: return null
        if (!entity.isValidFor(device.idRegistersMap)) {
            dropMap(device)
            return null
        }
        val parsed = runCatching { RegisterMapParser.parse(entity.json) }.getOrNull() ?: return null
        // keep a valid map stored in the meantime: views are bound to the map instance
        return maps.compute(device.key) { _, known ->
            known?.takeIf { it.isValidFor(device) } ?: CachedMap(entity.idRegistersMap, parsed)
        }?.map
    }

    /**
     * Forgets a map with another id than the stove's. The last reading goes with it: its buffer
     * must not be decoded with the new map.
     */
    private suspend fun dropMap(device: StoveDevice) {
        maps.remove(device.key)
        views.remove(device.key)
        db.cache().deleteRegisterMap(device.key)
        db.cache().deleteLastReading(device.key)
        log.i("register map id of ${device.name} changed, cached map discarded")
    }

    /** The map in memory if its id still matches the device list. */
    private fun currentMap(deviceKey: String): RegisterMap? = maps[deviceKey]?.takeIf { it.isValidFor(device(deviceKey)) }?.map

    private fun publish(deviceKey: String) {
        if (state.selectedKey != deviceKey) return
        val view = lastView(deviceKey)
        _state.update {
            it.copy(
                map = currentMap(deviceKey),
                reading = view?.reading,
                view = view?.let { v -> StoveView(v.reading, it.language) },
                lastSuccess = view?.reading?.timestamp,
            )
        }
    }

    suspend fun selectDevice(key: String) {
        settings.update { it.copy(selectedDeviceKey = key) }
        _state.update { it.copy(selectedKey = key, error = null, command = null, map = null, reading = null, view = null) }
        state.selected?.let { restoreCached(it) }
        scope.launch { runCatching { refresh(key) } }
    }

    /** Fetches the device list from the backend and stores it. Concurrent calls share one request. */
    suspend fun loadDevices(): List<StoveDevice> {
        val deferred = synchronized(inFlight) {
            devicesInFlight?.takeIf { it.isActive } ?: scope.async { doLoadDevices() }.also { devicesInFlight = it }
        }
        return deferred.await()
    }

    private suspend fun doLoadDevices(): List<StoveDevice> {
        _state.update { it.copy(loadingDevices = true) }
        try {
            val demo = settings.current().demoMode
            // published before the lock is released: a waiting write must already see a changed map id
            val devices = backendMutex.withLock {
                val loaded = backends.backend().devices()
                loaded.forEach { Redactor.know(it.id, it.idDevice, it.serial, it.mac, it.idRegistersMap) }
                localMutex.withLock {
                    db.devices().replace(demo, loaded.mapIndexed { i, d -> DeviceEntity.of(d, demo, i) })
                    loaded.forEach { cachedMap(it) } // discards maps whose id changed, also of stoves not selected
                    val current = state.selectedKey ?: settings.current().selectedDeviceKey
                    val selected = loaded.firstOrNull { it.key == current } ?: loaded.firstOrNull()
                    _state.update { it.copy(devices = loaded, selectedKey = selected?.key, session = backends.session(), error = null) }
                    selected?.let {
                        settings.update { s -> s.copy(selectedDeviceKey = it.key) }
                        restoreCached(it)
                    }
                }
                loaded
            }
            log.i("devices loaded: ${devices.size}")
            return devices
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = mapError(e)
            _state.update { it.copy(error = error) }
            log.w("device list failed: ${error.message}")
            throw error
        } finally {
            _state.update { it.copy(loadingDevices = false) }
        }
    }

    fun device(key: String): StoveDevice? = state.devices.firstOrNull { it.key == key }

    suspend fun deviceOrLoad(key: String): StoveDevice? = device(key) ?: db.devices().everything().firstOrNull { it.key == key }?.toDevice()

    /** Register map of a device: memory, local cache, then cloud. */
    suspend fun registerMap(device: StoveDevice, forceReload: Boolean = false): RegisterMap {
        if (!forceReload) cachedMap(device)?.let { return it }
        val loaded = backendMutex.withLock {
            backends.backend().registerMap(device).also {
                db.cache().saveRegisterMap(RegisterMapEntity(device.key, it.idRegistersMap, it.registersJson, clock.millis()))
                maps[device.key] = CachedMap(it.idRegistersMap, it.map)
                views.remove(device.key)
            }
        }
        log.i("register map loaded for ${device.name}: ${loaded.map.size} registers")
        publish(device.key)
        return loaded.map
    }

    /** Reads the stove. Concurrent calls for the same stove share one request. */
    suspend fun refresh(deviceKey: String? = state.selectedKey): StoveView {
        val key = deviceKey ?: throw StoveException.NotLoggedIn()
        val deferred = synchronized(inFlight) {
            inFlight[key]?.takeIf { it.isActive } ?: scope.async { doRefresh(key) }.also { inFlight[key] = it }
        }
        return deferred.await()
    }

    /** Last view of a device if it is not older than [maxAge], otherwise a fresh read. */
    suspend fun freshView(deviceKey: String, maxAge: Duration): StoveView {
        val v = lastView(deviceKey)
        if (v != null && Duration.between(v.reading.timestamp, clock.instant()) <= maxAge) return v
        return refresh(deviceKey)
    }

    /** The last view, unless it was decoded with a register map that is no longer valid. */
    fun lastView(deviceKey: String): StoveView? = views[deviceKey]?.takeIf { it.reading.map === currentMap(deviceKey) }

    /**
     * A read that starts after this call. A read already in flight may have started before the
     * command, so it is only waited for, never reused. Later callers still share the new read.
     */
    private suspend fun readAfterNow(deviceKey: String): StoveView {
        synchronized(inFlight) { inFlight[deviceKey] }?.join()
        return refresh(deviceKey)
    }

    private suspend fun doRefresh(key: String): StoveView {
        val device = deviceOrLoad(key) ?: throw StoveException.Protocol("unknown device $key")
        if (state.selectedKey == key) _state.update { it.copy(refreshing = true) }
        try {
            var map = registerMap(device)
            val raw = backendMutex.withLock { backends.backend().readBuffer(device) }
            // the device list may have reported another map id during the read
            device(key)?.takeIf { it.idRegistersMap != device.idRegistersMap }?.let { map = registerMap(it) }
            val now = clock.instant()
            val view = StoveView(StoveReading(map, raw, now), settings.current().language)
            views[key] = view
            db.cache().saveLastReading(LastReadingEntity(key, json.encodeToString(raw), now.toEpochMilli()))
            if (state.selectedKey == key) _state.update { it.copy(error = null) }
            publish(key)
            listeners.forEach { l -> runCatching { l.onReading(device, view) }.onFailure { log.w("listener: ${it.message}") } }
            return view
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = mapError(e)
            log.w("read failed: ${error.message}")
            if (state.selectedKey == key) _state.update { it.copy(error = error) }
            listeners.forEach { l -> runCatching { l.onReadFailed(device, error) } }
            throw error
        } finally {
            if (state.selectedKey == key) _state.update { it.copy(refreshing = false) }
        }
    }

    /**
     * Executes a command. The command is checked against the current state and the register map
     * before anything is sent. Manual on/off is checked against a read made for this command (if it
     * fails, nothing is sent); other commands may use a view up to [RepositoryTiming.precheckMaxAge]
     * old. Schedules read the stove themselves before they execute. UI commands return after the
     * stove accepted the write and are confirmed in the background; with [awaitConfirmation] the call waits for the confirmation.
     */
    suspend fun execute(
        command: StoveCommand,
        source: CommandSource = CommandSource.MANUAL,
        deviceKey: String? = state.selectedKey,
        awaitConfirmation: Boolean = source == CommandSource.SCHEDULE,
    ): CommandResult {
        val key = deviceKey ?: return CommandResult.Failed(StoveException.NotLoggedIn())
        val device = deviceOrLoad(key) ?: return CommandResult.Failed(StoveException.Protocol("unknown device"))
        val id = commandIds.incrementAndGet()
        val started = clock.instant()
        fun progress(phase: CommandProgress.Phase, error: Throwable? = null, over: Boolean = false) {
            if (source == CommandSource.SCHEDULE) return
            _state.update {
                // only SENDING takes over the status; a superseded or dismissed command reports nothing
                val owns = phase == CommandProgress.Phase.SENDING || it.command?.id == id
                if (owns && it.selectedKey == key) it.copy(command = CommandProgress(id, key, command, phase, started, error, over)) else it
            }
        }
        progress(CommandProgress.Phase.SENDING)
        val onOff = command == StoveCommand.TurnOn || command == StoveCommand.TurnOff
        val view = try {
            if (onOff && source != CommandSource.SCHEDULE) readAfterNow(key) else freshView(key, timing.precheckMaxAge)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            progress(CommandProgress.Phase.FAILED, e)
            return CommandResult.Failed(e)
        }
        val writes = try {
            CommandPlanner.plan(view, command)
        } catch (e: CommandRejected) {
            progress(CommandProgress.Phase.REJECTED, e)
            log.w("command $command rejected: ${e.reason}")
            return CommandResult.Rejected(e)
        }
        var overBudget = false
        if (writes.any { it.eeprom }) {
            val budget = EepromBudget(settings.current().eepromDailyLimit)
            val history = db.log().eepromSince(key, clock.millis() - Duration.ofDays(2).toMillis()).map(Instant::ofEpochMilli)
            if (!budget.allows(history, clock.instant(), clock.zone)) {
                if (source == CommandSource.SCHEDULE) {
                    val e = CommandRejected(CommandRejected.Reason.EEPROM_LIMIT, "EEPROM daily limit reached")
                    return CommandResult.Rejected(e)
                }
                overBudget = true
            }
            db.log().insertEeprom(EepromWriteEntity(deviceKey = key, timestamp = clock.millis(), source = source.name))
        }
        log.i("write ${writes.joinToString { it.key }} [$source]")
        try {
            backendMutex.withLock {
                // planned with a map that was replaced in the meantime: offsets may be wrong, send nothing
                if (view.reading.map !== currentMap(key)) throw StoveException.Protocol("register map changed, nothing sent")
                backends.backend().write(device, writes)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = mapError(e)
            progress(CommandProgress.Phase.FAILED, error, overBudget)
            log.w("write failed: ${error.message}")
            return CommandResult.Failed(error)
        }
        progress(CommandProgress.Phase.ACCEPTED, over = overBudget)
        if (!awaitConfirmation) {
            confirmJob?.cancel()
            confirmJob = scope.launch {
                val result = confirm(key, command, attempts = timing.uiConfirmAttempts, interval = timing.uiConfirmInterval)
                progress(
                    if (result is CommandResult.Confirmed) CommandProgress.Phase.CONFIRMED else CommandProgress.Phase.NOT_CONFIRMED,
                    over = overBudget,
                )
            }
            return CommandResult.Accepted
        }
        return confirm(key, command, attempts = timing.scheduleConfirmAttempts, interval = timing.scheduleConfirmInterval)
    }

    /** Reads the stove every [interval] until the command shows effect. Never re-sends the command. */
    private suspend fun confirm(key: String, command: StoveCommand, attempts: Int, interval: Duration): CommandResult {
        var last: StoveView? = null
        repeat(attempts) { attempt ->
            delay(if (attempt == 0) timing.firstConfirmDelay.toMillis() else interval.toMillis())
            val v = try {
                refresh(key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@repeat
            }
            last = v
            if (CommandPlanner.isConfirmed(command, v)) return CommandResult.Confirmed(v)
        }
        return CommandResult.Unconfirmed(last)
    }

    fun clearCommand() = _state.update { it.copy(command = null) }

    /**
     * Forgets the stoves of the cloud account, so that schedules, alarms, widget and workers leave them
     * alone. Profiles and schedules are keyed by device and apply again after the next login.
     */
    suspend fun removeCloudDevices() = localMutex.withLock { db.devices().deleteAll(demo = false) }

    /** Forgets cached data of the current session (logout / switching to demo). */
    suspend fun clearSessionData() {
        maps.clear()
        views.clear()
        db.cache().clearRegisterMaps()
        db.cache().clearLastReadings()
        _state.update { StoveUiState(language = it.language) }
    }

    private fun mapError(e: Exception): Exception = when (e) {
        is StoveException -> e
        is IOException -> StoveException.Network(e)
        else -> StoveException.Protocol(e.message ?: e.javaClass.simpleName)
    }
}

/** A register map in memory with the id it was loaded for. */
private class CachedMap(val idRegistersMap: String?, val map: RegisterMap) {
    fun isValidFor(device: StoveDevice?) = isMapValid(idRegistersMap, device?.idRegistersMap)
}

/** Waiting times of the command confirmation (shorter in tests). */
data class RepositoryTiming(
    val precheckMaxAge: Duration = Duration.ofSeconds(60),
    val firstConfirmDelay: Duration = Duration.ofSeconds(4),
    val uiConfirmInterval: Duration = Duration.ofSeconds(5),
    val uiConfirmAttempts: Int = 18,
    val scheduleConfirmInterval: Duration = Duration.ofSeconds(10),
    val scheduleConfirmAttempts: Int = 6,
)
