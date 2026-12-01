package app.pelletofen.data

import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.stove.StoveState
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MultiStoveHistoryTest {
    private val clock = MutableClock(Instant.parse("2026-12-01T05:00:00Z"), ZoneId.of("Europe/Berlin"))
    private lateinit var graph: TestGraph

    @Before fun setUp() = runBlocking<Unit> {
        graph = TestGraph(clock = clock)
        graph.session.startDemo()
        withTimeout(10_000) { while (graph.repository.state.devices.size < 2) delay(10) }
    }

    @After fun tearDown() = graph.close()

    @Test fun historyStoresAtMostOnePerMinute() = runBlocking<Unit> {
        val key = graph.repository.state.selectedKey!!
        graph.repository.refresh(key)
        graph.repository.refresh(key)
        clock.advance(Duration.ofMinutes(2))
        graph.repository.refresh(key)
        val rows = graph.history.load(key, Instant.EPOCH)
        assertEquals(2, rows.size)
        assertEquals(65.0, rows.last().waterSetpoint)
        assertEquals(StoveState.OFF.name, rows.last().state)
        assertNotNull(rows.last().waterTemp)
    }

    @Test fun twoStovesHaveSeparateStateSchedulesAndHistory() = runBlocking<Unit> {
        val (first, second) = graph.repository.state.devices
        assertEquals("Demo-Ofen", first.name)
        assertEquals("Demo-Werkstatt", second.name)
        graph.repository.refresh(first.key)
        graph.repository.execute(StoveCommand.TurnOn, deviceKey = first.key, awaitConfirmation = true)
        graph.repository.selectDevice(second.key)
        assertEquals(second.key, graph.settings.current().selectedDeviceKey)
        val v2 = graph.repository.refresh(second.key)
        assertEquals(StoveState.OFF, v2.state, "second stove is not affected")
        assertEquals(StoveState.STARTING, graph.repository.refresh(first.key).state)
        // schedules per stove
        val p = graph.schedules.addProfile(first.key, "Werktag")
        graph.schedules.saveEntry(ScheduleEntry(0, p, setOf(DayOfWeek.MONDAY), LocalTime.NOON, listOf(ScheduleAction.Power(true))))
        assertEquals(1, graph.schedules.load(first.key).entries.size)
        assertTrue(graph.schedules.load(second.key).entries.isEmpty())
        // history per stove
        assertTrue(graph.history.load(first.key, Instant.EPOCH).isNotEmpty())
        assertEquals(1, graph.history.load(second.key, Instant.EPOCH).size)
    }

    @Test fun summaryForWidgetAndTile() = runBlocking<Unit> {
        val key = graph.repository.state.selectedKey!!
        graph.repository.refresh(key)
        graph.repository.execute(StoveCommand.SetValue("temp_water_set", BigDecimal(68)), deviceKey = key, awaitConfirmation = true)
        val summary = graph.summary.load()!!
        assertEquals("Demo-Ofen", summary.name)
        assertEquals(0, BigDecimal(68).compareTo(summary.setpoint))
        assertEquals("OFF", summary.statusText)
        assertTrue(summary.canToggle)
    }
}
