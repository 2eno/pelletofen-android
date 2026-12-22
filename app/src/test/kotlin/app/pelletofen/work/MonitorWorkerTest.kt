package app.pelletofen.work

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import app.pelletofen.TestGraph
import app.pelletofen.data.db.DeviceEntity
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [MonitorWorker] (periodic read, history via reading listeners, schedule safety net): no session,
 * no device, API errors, cancellation, and that it never issues a write command.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "de")
class MonitorWorkerTest {
    private var graph: TestGraph? = null

    @After fun tearDown() {
        graph?.close()
    }

    private fun graph(latencyMillis: Long = 0): TestGraph {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        return TestGraph(demoLatencyMillis = latencyMillis).also {
            it.notifier.createChannels()
            graph = it
        }
    }

    private fun worker(g: TestGraph): MonitorWorker {
        val alarms = AlarmScheduler(g.context, g.schedules, g.settings, g.db, g.clock, g.log)
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                MonitorWorker(appContext, workerParameters, g.repository, g.settings, g.db, g.runner, alarms, g.log)
        }
        return TestListenableWorkerBuilder<MonitorWorker>(g.context).setWorkerFactory(factory).build()
    }

    private suspend fun startDemoWithDevice(g: TestGraph): String {
        g.session.startDemo()
        withTimeout(10_000) { while (g.repository.state.devices.isEmpty()) delay(10) }
        return g.repository.state.selectedKey!!
    }

    private suspend fun assertNoWrites(g: TestGraph, key: String? = null) {
        assertEquals(0, g.demo.writeCalls)
        if (key != null) assertEquals(0, g.db.log().eepromSince(key, 0).size)
    }

    @Test fun noSessionSucceedsWithoutReadOrWrite() = runBlocking<Unit> {
        val g = graph() // not logged in, not in demo mode, no devices
        assertEquals(ListenableWorker.Result.success(), worker(g).doWork())
        assertNoWrites(g)
    }

    @Test fun deviceWithoutCredentialsDoesNotCrash() = runBlocking<Unit> {
        val g = graph()
        // stale device row from an earlier login, but the credentials are gone
        g.db.devices().insert(listOf(DeviceEntity("k1", "1", "d1", "p", "Ofen", null, null, true, "m", null, false, 0)))
        assertEquals(ListenableWorker.Result.success(), worker(g).doWork())
        assertNoWrites(g, "k1")
    }

    @Test fun noDeviceSelectedSucceedsWithoutWrite() = runBlocking<Unit> {
        val g = graph()
        g.settings.update { it.copy(demoMode = true) } // demo mode, but no device has been loaded yet
        assertTrue(g.db.devices().all(true).isEmpty())
        assertEquals(ListenableWorker.Result.success(), worker(g).doWork())
        assertNoWrites(g)
    }

    @Test fun apiErrorIsSwallowedAndLoggedWithoutWrite() = runBlocking<Unit> {
        val g = graph()
        val key = startDemoWithDevice(g)
        g.demo.offline = true // every read throws StoveNotResponding
        assertEquals(ListenableWorker.Result.success(), worker(g).doWork())
        assertTrue(g.repository.state.error != null)
        assertNoWrites(g, key)
    }

    @Test fun successfulRunReadsAllDevicesAndNeverWrites() = runBlocking<Unit> {
        val g = graph()
        val key = startDemoWithDevice(g)
        assertEquals(ListenableWorker.Result.success(), worker(g).doWork())
        assertTrue(g.repository.lastView(key) != null)
        assertNoWrites(g, key)
    }

    @Test fun monitoringDisabledSkipsReading() = runBlocking<Unit> {
        val g = graph()
        val key = startDemoWithDevice(g)
        g.settings.update { it.copy(backgroundMonitoring = false) }
        assertEquals(ListenableWorker.Result.success(), worker(g).doWork())
        assertEquals(null, g.repository.lastView(key))
        assertNoWrites(g, key)
    }

    @Test fun cancellationIsRethrownAndNotReportedAsSuccess() = runBlocking<Unit> {
        val g = graph(latencyMillis = 60_000)
        // device already known (as after an earlier run); only the read is slow
        g.settings.update { it.copy(demoMode = true) }
        g.db.devices().insert(listOf(DeviceEntity("demo-1", "1", "demo-1", "demo", "Demo", null, null, true, "demo", null, true, 0)))
        var result: ListenableWorker.Result? = null
        val job = async(start = CoroutineStart.UNDISPATCHED) { result = worker(g).doWork() }
        delay(200) // the worker is now waiting for the (slow) read
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(null, result)
        assertFalse(job.isCompleted && result != null)
        assertNoWrites(g)
    }
}
