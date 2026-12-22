package app.pelletofen.widget

import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.demo.DemoStove
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.DeviceEntity
import app.pelletofen.data.db.LastReadingEntity
import app.pelletofen.data.db.RegisterMapEntity
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    private val clock = MutableClock(TEST_TIME, ZoneId.of("UTC"))
    private lateinit var graph: TestGraph
    private val demoStove = DemoStove(TEST_TIME, ZoneId.of("UTC"), initialWater = 58.0)

    @Before fun setUp() {
        graph = TestGraph(clock = clock)
    }

    @After fun tearDown() = graph.close()

    // ── helpers ─────────────────────────────────────────────────────────

    private val mapJson: String
        get() = DemoStove.registersJson

    private fun rawJsonFor(offsetSeconds: Long = 0): String {
        val raw = demoStove.read(TEST_TIME.plusSeconds(offsetSeconds)).raw
        return raw.entries.joinToString(",") { "\"${it.key}\":${it.value}" }.let { "{$it}" }
    }

    private suspend fun insertDevice(
        deviceKey: String = "DEV1",
        name: String = "Testofen",
        demo: Boolean = false,
    ) {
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
        rawJson: String = rawJsonFor(),
        mapJson: String = mapJson,
    ) {
        insertDevice(deviceKey, name)
        graph.db.cache().saveRegisterMap(
            RegisterMapEntity(deviceKey = deviceKey, idRegistersMap = "99", json = mapJson, fetchedAt = TEST_TIME.toEpochMilli()),
        )
        graph.db.cache().saveLastReading(
            LastReadingEntity(deviceKey = deviceKey, rawJson = rawJson, timestamp = TEST_TIME.toEpochMilli()),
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
            LastReadingEntity(deviceKey = "DEV1", rawJson = rawJsonFor(), timestamp = TEST_TIME.toEpochMilli()),
        )
        graph.settings.update { it.copy(selectedDeviceKey = "DEV1") }
        val result = graph.summary.load()
        assertNull(result)
    }

    // ── 4. no cached reading → null ─────────────────────────────────────

    @Test fun noCachedReadingReturnsNull() = runBlocking {
        insertDevice()
        graph.db.cache().saveRegisterMap(
            RegisterMapEntity(deviceKey = "DEV1", idRegistersMap = "99", json = mapJson, fetchedAt = TEST_TIME.toEpochMilli()),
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
            RegisterMapEntity(deviceKey = "DEV1", idRegistersMap = "99", json = mapJson, fetchedAt = TEST_TIME.toEpochMilli()),
        )
        graph.db.cache().saveLastReading(
            LastReadingEntity(deviceKey = "DEV1", rawJson = "this is not json", timestamp = TEST_TIME.toEpochMilli()),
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
        assertEquals(58, result.water.intValueExact())
        assertEquals(TEST_TIME, result?.updated)
    }

    // ── 7. demo mode filters non-demo devices ───────────────────────────

    @Test fun demoModeFiltersNonDemoDevices() = runBlocking {
        insertDevice("DEV1", "DemoStove", demo = true)
        insertDevice("DEV2", "RealStove", demo = false)
        graph.settings.update { it.copy(selectedDeviceKey = "DEV1", demoMode = true) }

        // only demo device DEV1 should be visible; but no cache → null
        val result = graph.summary.load()
        assertNull(result)

        // add cache for DEV1
        graph.db.cache().saveRegisterMap(
            RegisterMapEntity(deviceKey = "DEV1", idRegistersMap = "99", json = mapJson, fetchedAt = TEST_TIME.toEpochMilli()),
        )
        graph.db.cache().saveLastReading(
            LastReadingEntity(deviceKey = "DEV1", rawJson = rawJsonFor(), timestamp = TEST_TIME.toEpochMilli()),
        )

        val result2 = graph.summary.load()
        assertEquals("DemoStove", result2?.name)
    }

    // ── 8. alarm state ──────────────────────────────────────────────────

    @Test fun validDataShowsCanToggleOffWhenHeating() = runBlocking {
        populateValid()
        val result = graph.summary.load()

        assertNotNull(result)
        assertEquals(StoveState.HEATING, result?.state)
        // heating stove should be able to turn off
        assertEquals(true, result?.canToggle)
    }

    // ── 9. two devices, selects the right one ───────────────────────────

    @Test fun selectedSecondDeviceLoadsSecond() = runBlocking {
        insertDevice("DEV1", "FirstStove")
        insertDevice("DEV2", "SecondStove")
        graph.db.cache().saveRegisterMap(
            RegisterMapEntity(deviceKey = "DEV2", idRegistersMap = "99", json = mapJson, fetchedAt = TEST_TIME.toEpochMilli()),
        )
        graph.db.cache().saveLastReading(
            LastReadingEntity(deviceKey = "DEV2", rawJson = rawJsonFor(), timestamp = TEST_TIME.toEpochMilli()),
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
        assertEquals(65, result?.setpoint?.intValueExact())
    }

    companion object {
        private const val TEST_TIME = 1_732_000_000_000L // 2024-11-19T22:13:20Z
    }
}
