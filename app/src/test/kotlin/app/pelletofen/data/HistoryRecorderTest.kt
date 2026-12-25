package app.pelletofen.data

import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.register.StoveReading
import app.pelletofen.core.stove.StoveView
import app.pelletofen.ui.Fixtures
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HistoryRecorderTest {
    private val clock = MutableClock(Fixtures.t0, ZoneId.of("UTC"))
    private lateinit var graph: TestGraph
    private val device = Fixtures.device

    @Before fun setUp() {
        graph = TestGraph(clock = clock)
    }

    @After fun tearDown() = graph.close()

    private fun viewAt(offsetSeconds: Long): StoveView {
        val base = Fixtures.view()
        return StoveView(StoveReading(base.reading.map, base.reading.raw, Fixtures.t0.plusSeconds(offsetSeconds)))
    }

    private suspend fun rows() = graph.history.load(device.key, Instant.EPOCH)

    @Test fun firstReadingIsStored() = runBlocking<Unit> {
        graph.history.onReading(device, viewAt(0))
        val row = rows().single()
        assertEquals(Fixtures.t0, row.timestamp)
        assertTrue(row.waterTemp != null)
    }

    @Test fun duplicateSampleIsIgnored() = runBlocking<Unit> {
        graph.history.onReading(device, viewAt(0))
        graph.history.onReading(device, viewAt(0))
        assertEquals(1, rows().size)
    }

    @Test fun samplesWithinMinimumIntervalAreIgnored() = runBlocking<Unit> {
        graph.history.onReading(device, viewAt(0))
        graph.history.onReading(device, viewAt(30))
        graph.history.onReading(device, viewAt(54))
        assertEquals(1, rows().size)
        graph.history.onReading(device, viewAt(55))
        assertEquals(2, rows().size)
    }

    @Test fun olderSampleThanStoredIsIgnored() = runBlocking<Unit> {
        clock.advance(Duration.ofSeconds(600))
        graph.history.onReading(device, viewAt(600))
        graph.history.onReading(device, viewAt(0))
        assertEquals(listOf(Fixtures.t0.plusSeconds(600)), rows().map { it.timestamp })
    }

    @Test fun readingIsStoredAfterClockIsSetBack() = runBlocking<Unit> {
        graph.history.onReading(device, viewAt(0))
        clock.advance(Duration.ofHours(-1))
        graph.history.onReading(device, viewAt(-3600))
        assertEquals(listOf(Fixtures.t0.minusSeconds(3600), Fixtures.t0), rows().map { it.timestamp })
    }

    @Test fun minimumIntervalAppliesWhileClockRepeatsRecordedHour() = runBlocking<Unit> {
        for (second in 0L..3600L step 60) {
            clock.now = Fixtures.t0.plusSeconds(second)
            graph.history.onReading(device, viewAt(second))
        }
        assertEquals(61, rows().size)
        // The clock goes back by 1 h; readings arrive every 30 s, every second one is far enough apart.
        for (second in 10L..3580L step 30) {
            clock.now = Fixtures.t0.plusSeconds(second)
            graph.history.onReading(device, viewAt(second))
        }
        assertEquals(61 + 60, rows().size)
    }

    @Test fun duplicateSampleIsIgnoredAfterClockIsSetBack() = runBlocking<Unit> {
        graph.history.onReading(device, viewAt(0))
        clock.advance(Duration.ofHours(-1))
        graph.history.onReading(device, viewAt(0))
        assertEquals(1, rows().size)
    }

    @Test fun devicesAreRecordedSeparately() = runBlocking<Unit> {
        graph.history.onReading(device, viewAt(0))
        graph.history.onReading(Fixtures.device2, viewAt(0))
        assertEquals(1, rows().size)
        assertEquals(1, graph.history.load(Fixtures.device2.key, Instant.EPOCH).size)
    }

    @Test fun rowsOlderThanRetentionAreRemoved() = runBlocking<Unit> {
        graph.history.onReading(device, viewAt(0))
        clock.advance(Duration.ofDays(91))
        graph.history.onReading(device, viewAt(Duration.ofDays(91).seconds))
        assertEquals(listOf(Fixtures.t0.plus(Duration.ofDays(91))), rows().map { it.timestamp })
    }
}
