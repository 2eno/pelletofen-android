package app.pelletofen.schedule

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.cloud.FakeCloud
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.data.schedule.ExecResult
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Schedules of a logged-out account do not run, but are kept for the next login. */
@RunWith(RobolectricTestRunner::class)
class LogoutScheduleTest {
    private val zone = ZoneId.of("Europe/Berlin")

    // Monday 2026-11-30 05:50 local
    private val clock = MutableClock(LocalDateTime.parse("2026-11-30T05:50").atZone(zone).toInstant(), zone)
    private val server = MockWebServer()
    private val cloud = FakeCloud { clock.millis() / 1000 }
    private lateinit var graph: TestGraph

    @Before fun setUp() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        server.dispatcher = cloud
        server.start()
        graph = TestGraph(cloudUrl = server.url("/").toString(), clock = clock)
        graph.notifier.createChannels()
    }

    @After fun tearDown() {
        graph.close()
        server.shutdown()
    }

    private suspend fun login(): String {
        graph.session.login(cloud.email, cloud.password)
        withTimeout(10_000) { while (graph.repository.state.devices.isEmpty()) delay(20) }
        return graph.repository.state.selectedKey!!
    }

    private fun at(dateTime: String) {
        clock.now = LocalDateTime.parse(dateTime).atZone(zone).toInstant()
    }

    private fun notifications() = shadowOf(graph.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications

    @Test fun dueEntryAfterLogoutIsIgnoredAndRunsAgainAfterLogin() = runBlocking<Unit> {
        val key = login()
        graph.repository.refresh(key)
        graph.runner.run() // the first run only sets the checkpoint
        val profile = graph.schedules.addProfile(key, "Werktag")
        graph.schedules.saveEntry(
            ScheduleEntry(0, profile, DayOfWeek.entries.toSet(), LocalTime.parse("06:00"), listOf(ScheduleAction.WaterSetpoint(BigDecimal(70)))),
        )
        graph.session.logout()
        val writes = cloud.count("/deviceRequestWriting")

        // one run per attempt that would otherwise end in FAILED
        listOf("06:00:10", "06:01", "06:02", "06:03").forEach {
            at("2026-11-30T$it")
            val report = graph.runner.run()
            assertEquals(false, report.retryPending)
        }
        assertEquals(emptyList(), graph.db.log().recent(key))
        assertEquals(0, notifications().size)
        assertEquals(writes, cloud.count("/deviceRequestWriting"))

        at("2026-12-01T05:50")
        assertEquals(key, login())
        assertEquals("Werktag", graph.schedules.load(key).profiles.single().name)
        graph.runner.run()
        at("2026-12-01T06:00:10")
        graph.runner.run()
        assertEquals(ExecResult.SUCCESS.name, graph.db.log().recent(key).first().result)
        assertEquals(writes + 1, cloud.count("/deviceRequestWriting"))
    }
}
