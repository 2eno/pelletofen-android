package app.pelletofen.ui.schedule

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.schedule.ConflictDetector
import app.pelletofen.core.schedule.DayException
import app.pelletofen.core.schedule.EfficiencyPreset
import app.pelletofen.core.schedule.Occurrence
import app.pelletofen.core.schedule.RuleExport
import app.pelletofen.core.schedule.ScheduleCalculator
import app.pelletofen.core.schedule.ScheduleConflict
import app.pelletofen.core.schedule.ScheduleSet
import app.pelletofen.core.schedule.ScheduleTargets
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.db.ExecutionLogEntity
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.repo.StoveUiState
import app.pelletofen.data.schedule.ScheduleRepository
import app.pelletofen.data.schedule.ScheduleRunner
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.notify.Notifier
import app.pelletofen.ui.stove.ExportResult
import app.pelletofen.work.AlarmScheduler
import app.pelletofen.work.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Whether the stove's own timer (chrono_* registers) is switched on. The app does not show or
 * edit that timer; it only warns when both the stove timer and the app's schedules are active.
 */
data class ChronoInfo(val generalEnabled: Boolean?, val weekEnabled: Boolean?) {
    val active: Boolean get() = generalEnabled == true || weekEnabled == true

    companion object {
        fun of(reading: StoveReading): ChronoInfo? {
            if (reading.map.keys.none { it.startsWith("chrono_") }) return null
            fun flag(key: String) = reading.value(key)?.let { it.signum() != 0 }
            return ChronoInfo(flag("chrono_general_enable_set"), flag("chrono_week_enable_set"))
        }
    }
}

data class SchedulesUi(
    val stove: StoveUiState = StoveUiState(),
    val settings: AppSettings = AppSettings(),
    val set: ScheduleSet = ScheduleSet(emptyList(), emptyList()),
    val log: List<ExecutionLogEntity> = emptyList(),
    val conflicts: List<ScheduleConflict> = emptyList(),
    val targets: ScheduleTargets? = null,
    val eepromPerDay: Int = 0,
    val next: Occurrence? = null,
    val today: LocalDate = LocalDate.now(),
    val now: LocalTime = LocalTime.now(),
    val chrono: ChronoInfo? = null,
) {
    val skippedToday: Boolean get() = set.exceptions.any { it.date == today && it.profileId == null && it.kind.name == "SKIP" }
    val hasActiveEntries: Boolean get() = set.profiles.any { p -> p.active && set.entries.any { it.profileId == p.id && it.enabled } }
}

enum class ExportFormat { HOME_ASSISTANT, TEXT }

@HiltViewModel
class SchedulesViewModel @Inject constructor(
    private val repository: StoveRepository,
    private val schedules: ScheduleRepository,
    private val runner: ScheduleRunner,
    private val settingsRepository: SettingsRepository,
    private val db: AppDatabase,
    private val alarms: AlarmScheduler,
    private val work: WorkScheduler,
    private val notifier: Notifier,
    private val clock: Clock,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val deviceKey = repository.uiState.map { it.selectedKey }.distinctUntilChanged()

    private val data = deviceKey.flatMapLatest { key ->
        if (key == null) {
            flowOf(ScheduleSet(emptyList(), emptyList()) to emptyList())
        } else {
            combine(schedules.observe(key), db.log().observe(key)) { s, l -> s to l }
        }
    }

    val state: StateFlow<SchedulesUi> = combine(repository.uiState, settingsRepository.settings, data) { stove, s, (set, log) ->
        val map = stove.map
        val targets = map?.let { ScheduleTargets.resolve(it, stove.reading) }
        SchedulesUi(
            stove = stove,
            settings = s,
            set = set,
            log = log,
            conflicts = ConflictDetector.detect(set),
            targets = targets,
            eepromPerDay = targets?.let { ConflictDetector.eepromCommandsPerDay(set, it) } ?: 0,
            next = if (s.schedulesPaused) null else ScheduleCalculator.next(set, clock.instant(), clock.zone),
            today = LocalDate.now(clock),
            now = LocalTime.now(clock),
            chrono = stove.reading?.let { ChronoInfo.of(it) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SchedulesUi())

    private val _permissions = MutableStateFlow(permissions())
    val permissionState: StateFlow<PermissionState> = _permissions.asStateFlow()

    private val _exportResult = MutableStateFlow<ExportResult?>(null)
    val exportResult: StateFlow<ExportResult?> = _exportResult.asStateFlow()

    data class PermissionState(val exactAlarms: Boolean, val notifications: Boolean, val batteryUnrestricted: Boolean)

    private fun permissions() = PermissionState(
        exactAlarms = alarms.canScheduleExactAlarms(),
        notifications = notifier.canPost(),
        batteryUnrestricted = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true,
    )

    fun refreshPermissions() {
        _permissions.value = permissions()
        changed()
    }

    fun clearExportResult() {
        _exportResult.value = null
    }

    private fun key(): String? = repository.state.selectedKey

    /** Every change of the schedules goes through the runner, so that times already past are not executed. */
    private fun launchChange(block: suspend () -> Unit) {
        viewModelScope.launch {
            runner.change(block)
            changed()
        }
    }

    private fun changed() {
        viewModelScope.launch {
            alarms.reschedule()
            work.ensurePeriodic()
        }
    }

    fun selectDevice(key: String) {
        viewModelScope.launch { repository.selectDevice(key) }
    }

    fun addProfile(name: String) = launchChange { key()?.let { schedules.addProfile(it, name) } }

    fun addTemplates(names: List<String>) = launchChange {
        val key = key() ?: return@launchChange
        names.forEachIndexed { i, n -> schedules.addProfile(key, n, active = i < 2) }
    }

    /** Creates the inactive profile "Effizient" with the preset entries (see [EfficiencyPreset]). */
    fun addEfficiencyPreset(name: String) = launchChange {
        val key = key() ?: return@launchChange
        val targets = state.value.targets ?: return@launchChange
        val id = schedules.addProfile(key, name, active = false)
        EfficiencyPreset.entries(id, targets).forEach { schedules.saveEntry(it) }
    }

    fun renameProfile(id: Long, name: String) = launchChange { schedules.updateProfile(id, name = name) }

    fun setProfileActive(id: Long, active: Boolean) = launchChange { schedules.updateProfile(id, active = active) }

    fun copyProfile(id: Long, name: String) = launchChange { schedules.copyProfile(id, name) }

    fun deleteProfile(id: Long) = launchChange { schedules.deleteProfile(id) }

    fun setEntryEnabled(id: Long, enabled: Boolean) = launchChange { schedules.setEntryEnabled(id, enabled) }

    fun deleteEntry(id: Long) = launchChange { schedules.deleteEntry(id) }

    fun toggleSkipToday() = launchChange { key()?.let { schedules.toggleSkipDay(it, LocalDate.now(clock)) } }

    fun addException(exception: DayException) = launchChange { key()?.let { schedules.addException(it, exception) } }

    fun deleteException(id: Long) = launchChange { schedules.deleteException(id) }

    fun setPaused(paused: Boolean) {
        viewModelScope.launch {
            if (paused) settingsRepository.update { it.copy(schedulesPaused = true) } else runner.resume()
            changed()
        }
    }

    fun export(uri: Uri, format: ExportFormat) {
        val set = state.value.set
        viewModelScope.launch {
            _exportResult.value = runCatching {
                val text = when (format) {
                    ExportFormat.HOME_ASSISTANT -> RuleExport.homeAssistantYaml(set)
                    ExportFormat.TEXT -> RuleExport.text(set, RuleExport::hubitatLabel)
                }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                }
            }.fold({ ExportResult.SAVED }, { ExportResult.FAILED })
        }
    }

    val needsExactAlarmPermission: Boolean get() = Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2
}
