package app.pelletofen.ui

import android.os.Looper
import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.ui.dashboard.DashboardUi
import app.pelletofen.ui.dashboard.DashboardViewModel
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class DashboardViewModelTest {
    private val today = LocalDate.of(2026, 12, 1)
    private val clock = MutableClock(LocalDateTime.of(today, LocalTime.of(12, 0)).atZone(ZoneId.of("Europe/Berlin")).toInstant())
    private lateinit var graph: TestGraph
    private lateinit var viewModel: DashboardViewModel

    @Before fun setUp() {
        graph = TestGraph(clock = clock)
        runBlocking { graph.session.startDemo() }
        await("devices") { graph.repository.state.devices.size > 1 && graph.repository.state.selectedKey != null }
        viewModel = DashboardViewModel(graph.repository, graph.settings, graph.schedules, graph.demo, clock)
        graph.scope.launch { viewModel.state.collect {} }
    }

    @After fun tearDown() = graph.close()

    private val ui: DashboardUi get() = viewModel.state.value

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) throw AssertionError(what)
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun addEntries(deviceKey: String, vararg times: String) = runBlocking {
        val profile = graph.schedules.addProfile(deviceKey, "Werktag")
        times.forEach {
            graph.schedules.saveEntry(
                ScheduleEntry(0, profile, DayOfWeek.entries.toSet(), LocalTime.parse(it), listOf(ScheduleAction.Power(false))),
            )
        }
    }

    private fun nextTime() = ui.next?.entry?.time?.toString()

    @Test fun followsTheSelectedStove() {
        val (first, second) = graph.repository.state.devices.map { it.key }
        addEntries(first, "13:00")
        addEntries(second, "14:00")
        viewModel.selectDevice(first)
        await("first stove") { nextTime() == "13:00" }
        viewModel.selectDevice(second)
        await("second stove") { nextTime() == "14:00" }
    }

    @Test fun movesOnOnceTheShownTimeHasPassed() {
        addEntries(graph.repository.state.selectedKey!!, "12:01", "13:00")
        await("first entry") { nextTime() == "12:01" }
        clock.advance(Duration.ofMinutes(1))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        await("second entry") { nextTime() == "13:00" }
        assertEquals(today, ui.next?.date)
    }

    @Test fun dayChangesAtMidnightWhileTheNextActionStaysTheSame() {
        addEntries(graph.repository.state.selectedKey!!, "06:00")
        await("entry") { nextTime() == "06:00" }
        clock.advance(Duration.ofHours(12))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        await("new day") { ui.today == today.plusDays(1) }
        assertEquals(today.plusDays(1), ui.next?.date)
    }

    @Test fun pausedSchedulesHaveNoNextAction() {
        addEntries(graph.repository.state.selectedKey!!, "13:00")
        await("entry") { ui.next != null }
        runBlocking { graph.settings.update { it.copy(schedulesPaused = true) } }
        await("paused") { ui.schedulesPaused }
        assertNull(ui.next)
    }

    @Test fun pausedWithoutActiveEntriesShowsNothing() {
        runBlocking { graph.settings.update { it.copy(schedulesPaused = true) } }
        await("settings") { ui.settings.schedulesPaused }
        assertEquals(false, ui.schedulesPaused)
        assertNull(ui.next)
    }
}
