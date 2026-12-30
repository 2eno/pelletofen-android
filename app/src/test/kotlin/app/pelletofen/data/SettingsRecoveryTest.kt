package app.pelletofen.data

import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.data.schedule.ExecResult
import app.pelletofen.data.settings.AppSettings
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** An unreadable settings file is replaced, with the schedules paused. */
@RunWith(RobolectricTestRunner::class)
class SettingsRecoveryTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val clock = MutableClock(LocalDateTime.parse("2026-11-30T05:50").atZone(zone).toInstant(), zone)

    // a field header that announces more bytes than follow: not a valid preferences protobuf
    private val graph = TestGraph(clock = clock, settingsBytes = byteArrayOf(0x0A, 0x7F, 0x01))

    @After fun tearDown() = graph.close()

    @Test fun corruptFileIsReplacedByDefaultsWithSchedulesPaused() = runBlocking<Unit> {
        val expected = AppSettings(schedulesPaused = true)
        assertEquals(expected, graph.settings.current())
        assertEquals(false, graph.settings.current().expertMode)

        graph.settings.update { it.copy(catchUpMinutes = 45) }

        assertEquals(expected.copy(catchUpMinutes = 45), graph.settings.current())
    }

    @Test fun dueOnEntryAfterResetSendsNoWrite() = runBlocking<Unit> {
        graph.session.startDemo()
        withTimeout(10_000) { while (graph.repository.state.devices.isEmpty()) delay(10) }
        val deviceKey = graph.repository.state.selectedKey!!
        graph.repository.refresh(deviceKey)
        // the first run only sets the checkpoint
        graph.runner.run()
        val profile = graph.schedules.addProfile(deviceKey, "Werktag")
        val everyDay = java.time.DayOfWeek.entries.toSet()
        graph.schedules.saveEntry(ScheduleEntry(0, profile, everyDay, LocalTime.parse("06:00"), listOf(ScheduleAction.Power(true))))

        clock.now = LocalDateTime.parse("2026-11-30T06:00:10").atZone(zone).toInstant()
        graph.runner.run()

        assertEquals(0, graph.demo.writeCalls)
        assertEquals(ExecResult.PAUSED_USER.name, graph.db.log().recent(deviceKey).single().result)
    }
}
