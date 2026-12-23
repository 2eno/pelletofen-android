package app.pelletofen.notify

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.TestGraph
import app.pelletofen.core.backend.StoveException
import app.pelletofen.ui.Fixtures
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AlertMonitorTest {
    private lateinit var graph: TestGraph
    private val device = Fixtures.device

    @Before fun setUp() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        graph = TestGraph()
        graph.notifier.createChannels()
    }

    @After fun tearDown() = graph.close()

    private fun channels(): List<String?> =
        shadowOf(graph.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications.map { it.channelId }

    private fun count(type: app.pelletofen.data.settings.NotificationType) = channels().count { it == Notifier.channelId(type) }

    /** The same tag and id replace each other, so the user dismissing it is simulated before re-arming checks. */
    private fun dismissAll() = (graph.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll()

    private val monitor get() = graph.alertMonitor

    private suspend fun alarmReading() = monitor.onReading(device, Fixtures.view(alarm = true))

    private suspend fun okReading() = monitor.onReading(device, Fixtures.view())

    @Test fun alarmNotifiesOnlyOnce() = runBlocking<Unit> {
        alarmReading()
        alarmReading()
        alarmReading()
        assertEquals(1, channels().size)
    }

    @Test fun alarmNotifiesAgainAfterItCleared() = runBlocking<Unit> {
        alarmReading()
        okReading()
        assertNull(graph.db.cache().alertState(device.key)!!.alarmCode)
        dismissAll()
        alarmReading()
        assertEquals(1, channels().size, "notified again")
    }

    @Test fun noAlarmNoNotification() = runBlocking<Unit> {
        okReading()
        okReading()
        assertEquals(0, channels().size)
    }

    @Test fun pelletsLowNotifiesOnceAndRearmsAfterRefill() = runBlocking<Unit> {
        val low = Fixtures.view(pelletsLow = true)
        monitor.onReading(device, low)
        monitor.onReading(device, low)
        assertEquals(1, count(app.pelletofen.data.settings.NotificationType.PELLETS))
        okReading()
        dismissAll()
        monitor.onReading(device, low)
        assertEquals(1, count(app.pelletofen.data.settings.NotificationType.PELLETS))
    }

    @Test fun offlineNotifiesAfterConfiguredFailuresOnly() = runBlocking<Unit> {
        val error = StoveException.StoveNotResponding(30)
        repeat(AlertMonitor.OFFLINE_AFTER_FAILURES - 1) { monitor.onReadFailed(device, error) }
        assertEquals(0, channels().size)
        monitor.onReadFailed(device, error)
        assertEquals(1, channels().size)
        monitor.onReadFailed(device, error)
        monitor.onReadFailed(device, error)
        assertEquals(1, channels().size, "offline is notified once")
    }

    @Test fun successfulReadingResetsFailureCountAndOfflineState() = runBlocking<Unit> {
        val error = StoveException.StoveNotResponding(30)
        repeat(AlertMonitor.OFFLINE_AFTER_FAILURES) { monitor.onReadFailed(device, error) }
        assertEquals(1, channels().size)
        okReading()
        val state = graph.db.cache().alertState(device.key)!!
        assertEquals(0, state.consecutiveFailures)
        assertEquals(false, state.offline)
        assertEquals(0, channels().size, "offline notification is cancelled")
        repeat(AlertMonitor.OFFLINE_AFTER_FAILURES) { monitor.onReadFailed(device, error) }
        assertEquals(1, channels().size, "offline notifies again after recovery")
    }

    @Test fun otherErrorsDoNotCountAsOffline() = runBlocking<Unit> {
        repeat(AlertMonitor.OFFLINE_AFTER_FAILURES + 2) { monitor.onReadFailed(device, StoveException.InvalidCredentials()) }
        assertEquals(0, channels().size)
        assertNull(graph.db.cache().alertState(device.key))
    }

    @Test fun networkFailureAlsoGoesOffline() = runBlocking<Unit> {
        repeat(AlertMonitor.OFFLINE_AFTER_FAILURES) { monitor.onReadFailed(device, StoveException.Network(java.io.IOException())) }
        assertEquals(1, count(app.pelletofen.data.settings.NotificationType.OFFLINE))
    }

    private fun refusePosting() = shadowOf(ApplicationProvider.getApplicationContext<Application>()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

    private fun allowPosting() = shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    /** Refused first, then allowed with the condition unchanged: exactly one notification, never a second one. */
    private suspend fun assertNotifiedOnceAfterRefusal(reading: suspend () -> Unit) {
        refusePosting()
        reading()
        assertEquals(0, channels().size)
        allowPosting()
        reading()
        assertEquals(1, channels().size, "notified once posting is allowed")
        dismissAll()
        reading()
        reading()
        assertEquals(0, channels().size, "not notified again")
    }

    @Test fun refusedAlarmIsNotifiedOnceAllowed() = runBlocking<Unit> {
        assertNotifiedOnceAfterRefusal { alarmReading() }
    }

    @Test fun refusedPelletsLowIsNotifiedOnceAllowed() = runBlocking<Unit> {
        assertNotifiedOnceAfterRefusal { monitor.onReading(device, Fixtures.view(pelletsLow = true)) }
    }

    @Test fun refusedOfflineIsNotifiedOnceAllowed() = runBlocking<Unit> {
        val error = StoveException.StoveNotResponding(30)
        refusePosting()
        repeat(AlertMonitor.OFFLINE_AFTER_FAILURES - 1) { monitor.onReadFailed(device, error) }
        assertNotifiedOnceAfterRefusal { monitor.onReadFailed(device, error) }
    }

    @Test fun alarmClassifierMapsKinds() {
        assertEquals(AlarmKind.IGNITION, AlarmClassifier.kind("Ignition failed"))
        assertEquals(AlarmKind.PELLETS, AlarmClassifier.kind("Pellet finished"))
        assertEquals(AlarmKind.OTHER, AlarmClassifier.kind("Overheat"))
        assertEquals(AlarmKind.OTHER, AlarmClassifier.kind(null))
    }
}
