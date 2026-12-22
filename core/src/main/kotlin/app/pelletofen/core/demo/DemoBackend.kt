package app.pelletofen.core.demo

import app.pelletofen.core.backend.LoadedRegisterMap
import app.pelletofen.core.backend.StoveBackend
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.RegisterWrite
import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Backend with two simulated stoves. No network, no login. */
class DemoBackend(
    private val clock: Clock = Clock.systemDefaultZone(),
    private val latencyMillis: Long = 600,
) : StoveBackend {
    override val isDemo: Boolean = true

    private val mutex = Mutex()
    private val stoves = linkedMapOf<String, DemoStove>()

    /** Simulates an unreachable stove (for UI testing of offline hints). */
    @Volatile
    var offline: Boolean = false

    /** Number of write calls received (tests assert that read-only paths never write). */
    @Volatile
    var writeCalls: Int = 0
        private set

    val devices = listOf(
        StoveDevice(
            id = "1",
            idDevice = "demo-1",
            idProduct = "demo",
            name = "Demo-Ofen",
            serial = "DEMO-0001",
            productName = "Simulierter Wasserofen 22 kW",
            isOnline = true,
            idRegistersMap = "demo",
        ),
        StoveDevice(
            id = "2",
            idDevice = "demo-2",
            idProduct = "demo",
            name = "Demo-Werkstatt",
            serial = "DEMO-0002",
            productName = "Simulierter Wasserofen 22 kW",
            isOnline = true,
            idRegistersMap = "demo",
        ),
    )

    private fun now(): Instant = clock.instant()

    @Synchronized
    fun stove(device: StoveDevice): DemoStove = stoves.getOrPut(device.key) { DemoStove(now(), clock.zone) }

    override suspend fun devices(): List<StoveDevice> {
        delay(latencyMillis / 2)
        return devices
    }

    override suspend fun registerMap(device: StoveDevice): LoadedRegisterMap {
        delay(latencyMillis / 2)
        return LoadedRegisterMap(DemoStove.loadMap(), DemoStove.registersJson, device.idRegistersMap)
    }

    override suspend fun readBuffer(device: StoveDevice): Map<Int, Long> {
        delay(latencyMillis)
        if (offline) throw StoveException.StoveNotResponding(30)
        return mutex.withLock { stove(device).read(now()) }
    }

    override suspend fun write(device: StoveDevice, writes: List<RegisterWrite>) {
        writeCalls++
        delay(latencyMillis)
        if (offline) throw StoveException.WriteNotConfirmed("timeout")
        mutex.withLock {
            stove(device).write(now(), writes.map { it.offset }, writes.map { it.mask }, writes.map { it.raw })
        }
    }

    suspend fun triggerAlarm(device: StoveDevice, code: Int) = mutex.withLock { stove(device).triggerAlarm(now(), code) }

    suspend fun resetAlarm(device: StoveDevice) = mutex.withLock { stove(device).resetAlarm(now()) }

    suspend fun setPelletReserve(device: StoveDevice, low: Boolean) = mutex.withLock { stove(device).pelletReserve = low }
}
