package app.pelletofen.ui

import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.pelletofen.TestGraph
import app.pelletofen.cloud.FakeCloud
import app.pelletofen.ui.login.LoginViewModel
import app.pelletofen.work.WorkScheduler
import kotlin.test.assertEquals
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class LoginViewModelTest {
    private val server = MockWebServer()
    private val cloud = FakeCloud { System.currentTimeMillis() / 1000 }
    private lateinit var graph: TestGraph
    private lateinit var viewModel: LoginViewModel
    private lateinit var workManager: WorkManager

    @Before fun setUp() {
        server.dispatcher = cloud
        server.start()
        graph = TestGraph(cloudUrl = server.url("/").toString())
        WorkManagerTestInitHelper.initializeTestWorkManager(graph.context)
        workManager = WorkManager.getInstance(graph.context)
        val work = WorkScheduler(graph.context, graph.settings, graph.schedules, graph.scope)
        viewModel = LoginViewModel(graph.session, graph.settings, graph.log, graph.repository, work)
    }

    @After fun tearDown() {
        graph.close()
        server.shutdown()
    }

    private fun scheduleWork() = workManager.getWorkInfosForUniqueWork(WorkScheduler.SCHEDULE_WORK).get()

    private fun awaitIdle() {
        val end = System.currentTimeMillis() + 10_000
        do {
            Thread.sleep(20)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        } while (viewModel.state.value.busy && System.currentTimeMillis() < end)
    }

    // logout removes the devices and with them the schedule alarm: login has to set it again
    @Test fun loginRunsSchedulesOnceDevicesAreLoaded() {
        viewModel.login(cloud.email, cloud.password)
        awaitIdle()
        assertEquals(1, scheduleWork().size)
        assertEquals(1, graph.repository.state.devices.size)
    }

    @Test fun failedDeviceListDoesNotFailTheLogin() {
        cloud.deviceListBody = "no json"
        viewModel.login(cloud.email, cloud.password)
        awaitIdle()
        assertEquals(null, viewModel.state.value.error)
        assertEquals(0, scheduleWork().size)
    }

    @Test fun failedLoginStartsNoScheduleRun() {
        viewModel.login(cloud.email, "wrong")
        awaitIdle()
        assertEquals(0, scheduleWork().size)
    }
}
