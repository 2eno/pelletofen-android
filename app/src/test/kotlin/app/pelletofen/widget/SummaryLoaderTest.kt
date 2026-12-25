package app.pelletofen.widget

import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.command.CommandPlanner
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.DeviceEntity
import app.pelletofen.data.db.LastReadingEntity
import app.pelletofen.data.db.RegisterMapEntity
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Tests for [SummaryLoader.load].
 *
 * Covers: no devices, missing selected key, missing cache, corrupt JSON, valid data,
 * demo-mode filtering, alarm state, temperature values, and multi-device fallback.
 */
@RunWith(RobolectricTestRunner::class)
class SummaryLoaderTest {

    private val testTime: Instant = Instant.ofEpochMilli(TEST_TIME) // 2024-11-19T22:13:20Z
    private val clock = MutableClock(testTime, ZoneId.of("UTC"))
    private lateinit var graph: TestGraph
    private val clockZone = ZoneId.of("UTC")

    @Before fun setUp() {
        graph = TestGraph(clock = clock)
    }

    @After fun tearDown() = graph.close()

    // ── helpers ─────────────────────────────────────────────────────────

    private val mapJson: String
        get() = DemoStove.registersJson

    /** Build a heating demo stove: switched on through the planner 300 s before testTime. */
    private fun heatingDemoStove(): DemoStove {
        val start = testTime.minusSeconds(300)
        val stove = DemoStove(start, clockZone, initialWater = 58.0)
        val view = StoveView(StoveReading(stove.map, stove.read(start), start))
        val writes = CommandPlanner.plan(view, StoveCommand.TurnOn)
        stove.write(start, writes.map { it.offset }, writes.map { it.mask }, writes.map { it.raw })
        return stove
    }

    private fun rawJsonFor(stove: DemoStove, offsetMillis: Long = 0): String {
        val raw = stove.read(testTime.plusMillis(offsetMillis))
        return raw.entries.joinToString(",") { "\"${it.key}\":${it.value}" }.let { "{$it}" }
    }

    private suspend fun insertDevice(deviceKey: String = "DEV1", name: String = "Testofen", demo: Boolean = false) {
        graph.db.devices().insert(
            listOf(
                DeviceEntity(
                    key = deviceKey, id = deviceKey, idDevice = deviceKey,
                    idProduct = "PROD1", name = name, serial = "SN1",
                    productName = "TestStove", isOnline = true,
                    idRegistersMap = "99", mac = "AA:BB:CC",
                    demo = demo, sortIndex = 0,
                ),
            ),
        )
    }

    private suspend fun populateValid(
        deviceKey: String = "DEV1",
        name: String = "Testofen",
        stove: DemoStove = heatingDemoStove(),
        mapJson: String = this@SummaryLoaderTest.mapJson,
    ) {
        insertDevice(deviceKey, name)
        graph.db.cache().saveRegisterMap(
            RegisterMapEntity(deviceKey = deviceKey, idRegistersMap = "99", json = mapJson, fetchedAt = testTime.toEpochMilli()),
        )
        graph.db.cache().saveLastReading(
            LastReadingEntity(deviceKey = deviceKey, rawJson = rawJsonFor(stove), timestamp = testTime.toEpochMilli()),
        )
        graph.settings.update { it.copy(selectedDeviceKey = deviceKey) }
    }

    // ── 1. no devices ───────────────────────────────────────────────────

    @Test fun noDevicesReturnsNull() = runBlocking {
        val result = graph.summary.load()
        assertNull(result)
    }

    // ── 2. selected key missing, falls back to first device ─────────────

    @Test fun selectedKeyUnknownFallsBackToFirstDevice() = runBlocking {
        populateValid()
        graph.settings.update { it.copy(selectedDeviceKey = "NONEXISTENT") }
        val result = graph.summary.load()
        assertEquals("Testofen", result?.name)
    }

    // ── 3. no cached map → null ─────────────────────────────────────────

    @Test fun noCachedMapReturnsNull() = runBlocking {
        insertDevice()
        graph.db.cache().saveLastReading(
            LastReadingEntity(deviceKey = "DEV1", rawJson = rawJsonFor(heatingDemoStove()), timestamp = testTime.toEpochMilli()),
        )
        graph.settings.update { it.copy(selectedDeviceKey = "DEV1") }
        val result = graph.summary.load()
        assertNull(result)
    }

    // ── 3b. cached map belongs to another map id → null, unknown id → used ──

    @Test fun outdatedMapReturnsNull() = runBlocking {
        populateValid()
        val device = graph.db.devices().everything().single()
        graph.db.devices().insert(listOf(device.copy(idRegistersMap = "100")))
        assertNull(graph.summary.load())
    }

    @Test fun unknownMapIdKeepsTheSummary() = runBlocking {
        populateValid()
        val device = graph.db.devices().everything().single()
        graph.db.devices().insert(listOf(device.copy(idRegistersMap = null)))
        assertEquals("Testofen", graph.summary.load()?.name)
    }

    // ── 4. no cached reading → null ─────────────────────────────────────

    @Test fun noCachedReadingReturnsNull() = runBlocking {
        insertDevice()
        graph.db.cache().saveRegisterMap(
            RegisterMapEntity(deviceKey = "DEV1", idRegistersMap = "99", json = mapJson, fetchedAt = testTime.toEpochMilli()),
        )
        graph.settings.update { it.copy(selectedDeviceKey = "DEV1") }
        val result = graph.summary.load()
        assertNull(result)
    }

    // ── 5. corrupt JSON → null, no crash ─────────────────────────────────

    @Test fun corruptMapJsonReturnsNull() = runBlocking {
        populateValid(mapJson = "not json at all")
        val result = graph.summary.load()
        assertNull(result)
    }

    @Test fun corruptRawJsonReturnsNull() = runBlocking {
        insertDevice()
        graph.db.cache().saveRegisterMap(
            RegisterMapEntity(deviceKey = "DEV1", idRegistersMap = "99", json = mapJson, fetchedAt = testTime.toEpochMilli()),
        )
        graph.db.cache().saveLastReading(
            LastReadingEntity(deviceKey = "DEV1", rawJson = "this is not json", timestamp = testTime.toEpochMilli()),
        )
        graph.settings.update { it.copy(selectedDeviceKey = "DEV1") }
        val result = graph.summary.load()
        assertNull(result)
    }

    // ── 6. valid data ───────────────────────────────────────────────────

    @Test fun validDataReturnsCorrectSummary() = runBlocking {
        populateValid()
        val result = graph.summary.load()

        assertEquals("Testofen", result?.name)
        assertEquals(StoveState.HEATING, result?.state)
        assertNotNull(result?.water)
        val water = result.water
        assertTrue(water >= java.math.BigDecimal(58) && water <= java.math.BigDecimal(70), "water $water")
        assertEquals(testTime, result.updated)
    }

    // ── 7. demo mode filters non-demo devices ───────────────────────────

    @Test fun demoModeFiltersNonDemoDevices() = runBlocking {
        insertDevice("DEV1", "RealStove", demo = false)
        insertDevice("DEV2", "DemoStove", demo = true)
        for (key in listOf("DEV1", "DEV2")) {
            graph.db.cache().saveRegisterMap(
                RegisterMapEntity(deviceKey = key, idRegistersMap = "99", json = mapJson, fetchedAt = testTime.toEpochMilli()),
            )
            graph.db.cache().saveLastReading(
                LastReadingEntity(deviceKey = key, rawJson = rawJsonFor(heatingDemoStove()), timestamp = testTime.toEpochMilli()),
            )
        }
        // selection points at the non-demo device, but demo mode hides it -> fallback to the demo device
        graph.settings.update { it.copy(selectedDeviceKey = "DEV1", demoMode = true) }
        assertEquals("DemoStove", graph.summary.load()?.name)
    }

    // ── 8. canToggle and alarm state ────────────────────────────────────

    @Test fun alarmReadingShowsAlarmAndBlocksToggle() = runBlocking {
        val stove = heatingDemoStove()
        stove.triggerAlarm(testTime, 1)
        populateValid(stove = stove)
        val result = graph.summary.load()

        assertNotNull(result)
        assertNotNull(result.alarm)
        assertEquals(StoveState.ALARM, result.state)
        assertTrue(!result.canToggle)
    }

    @Test fun validDataShowsCanToggleOffWhenHeating() = runBlocking {
        populateValid()
        val result = graph.summary.load()

        assertNotNull(result)
        assertEquals(StoveState.HEATING, result.state)
        // heating stove should be able to turn off
        assertTrue(result.canToggle == true)
    }

    // ── 9. two devices, selects the right one ───────────────────────────

    @Test fun selectedSecondDeviceLoadsSecond() = runBlocking {
        insertDevice("DEV1", "FirstStove")
        insertDevice("DEV2", "SecondStove")
        graph.db.cache().saveRegisterMap(
            RegisterMapEntity(deviceKey = "DEV2", idRegistersMap = "99", json = mapJson, fetchedAt = testTime.toEpochMilli()),
        )
        graph.db.cache().saveLastReading(
            LastReadingEntity(deviceKey = "DEV2", rawJson = rawJsonFor(heatingDemoStove()), timestamp = testTime.toEpochMilli()),
        )
        graph.settings.update { it.copy(selectedDeviceKey = "DEV2") }

        val result = graph.summary.load()
        assertEquals("SecondStove", result?.name)
    }

    // ── 10. setpoint present ────────────────────────────────────────────

    @Test fun validDataShowsWaterSetpoint() = runBlocking {
        populateValid()
        val result = graph.summary.load()

        assertNotNull(result)
        // DemoStove sets temp_water_set to 65
        assertEquals(65, result.setpoint?.intValueExact())
    }

    companion object {
        private const val TEST_TIME = 1_732_000_000_000L // 2024-11-19T22:13:20Z
    }
}
