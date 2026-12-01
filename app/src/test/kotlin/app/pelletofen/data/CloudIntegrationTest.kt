package app.pelletofen.data

import app.pelletofen.TestGraph
import app.pelletofen.cloud.FakeCloud
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.CommandRejected
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.stove.StoveState
import app.pelletofen.data.repo.CommandResult
import app.pelletofen.data.repo.CommandSource
import app.pelletofen.data.repo.Session
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** App + cloud client against a simulated cloud (MockWebServer). */
@RunWith(RobolectricTestRunner::class)
class CloudIntegrationTest {
    private val server = MockWebServer()
    private val cloud = FakeCloud { System.currentTimeMillis() / 1000 }
    private lateinit var graph: TestGraph

    @Before fun setUp() {
        cloud.readWaitingPolls = 1
        cloud.writeWaitingPolls = 1
        server.dispatcher = cloud
        server.start()
        graph = TestGraph(cloudUrl = server.url("/").toString())
    }

    @After fun tearDown() {
        graph.close()
        server.shutdown()
    }

    private suspend fun loggedIn() {
        graph.session.login(cloud.email, cloud.password)
        withTimeout(10_000) { while (graph.repository.state.devices.isEmpty()) delay(20) }
    }

    @Test fun loginLoadsDevicesAndReads() = runBlocking<Unit> {
        loggedIn()
        val state = graph.repository.state
        assertEquals(Session.Cloud(cloud.email), state.session)
        assertEquals("Wohnzimmer", state.selected?.name)
        val view = graph.repository.refresh()
        assertEquals(StoveState.HEATING, view.state)
        assertEquals(0, BigDecimal(65).compareTo(view.waterSetpoint?.value))
        assertNotNull(graph.db.cache().registerMap(state.selectedKey!!), "register map cached")
        assertNotNull(graph.secrets.credentials())
        assertEquals(false, graph.settings.current().demoMode)
    }

    @Test fun wrongPasswordKeepsLoggedOut() = runBlocking<Unit> {
        val e = runCatching { graph.session.login(cloud.email, "falsch") }.exceptionOrNull()
        assertIs<StoveException.InvalidCredentials>(e)
        assertNull(graph.secrets.credentials())
        assertEquals(Session.LoggedOut, graph.backends.session())
    }

    @Test fun concurrentRefreshesShareOneRead() = runBlocking<Unit> {
        loggedIn()
        graph.repository.refresh() // loads the register map
        val before = cloud.count("/deviceGetBufferReading")
        cloud.readWaitingPolls = 3
        coroutineScope { (1..5).map { async { graph.repository.refresh() } }.awaitAll() }
        assertEquals(before + 1, cloud.count("/deviceGetBufferReading"))
    }

    @Test fun writeIsSentOnceAndConfirmed() = runBlocking<Unit> {
        loggedIn()
        graph.repository.refresh()
        val result = graph.repository.execute(
            StoveCommand.SetValue("temp_water_set", BigDecimal(70)),
            source = CommandSource.SCHEDULE,
        )
        assertIs<CommandResult.Confirmed>(result)
        assertEquals(1, cloud.count("/deviceRequestWriting"))
        assertEquals(1, graph.db.log().eepromSince(graph.repository.state.selectedKey!!, 0).size)
    }

    @Test fun outOfRangeIsNeverSent() = runBlocking<Unit> {
        loggedIn()
        graph.repository.refresh()
        val result = graph.repository.execute(StoveCommand.SetValue("temp_water_set", BigDecimal(95)))
        assertIs<CommandResult.Rejected>(result)
        assertEquals(CommandRejected.Reason.OUT_OF_RANGE, result.reason.reason)
        assertEquals(0, cloud.count("/deviceRequestWriting"))
    }

    @Test fun eepromLimitStopsScheduleWrites() = runBlocking<Unit> {
        loggedIn()
        graph.settings.update { it.copy(eepromDailyLimit = 1) }
        graph.repository.refresh()
        assertIs<CommandResult.Confirmed>(
            graph.repository.execute(StoveCommand.SetValue("power_set", BigDecimal(4)), source = CommandSource.SCHEDULE),
        )
        val second = graph.repository.execute(StoveCommand.SetValue("power_set", BigDecimal(2)), source = CommandSource.SCHEDULE)
        assertIs<CommandResult.Rejected>(second)
        assertEquals(1, cloud.count("/deviceRequestWriting"))
    }

    @Test fun uiCommandReportsProgress() = runBlocking<Unit> {
        loggedIn()
        graph.repository.refresh()
        val result = graph.repository.execute(StoveCommand.TurnOff)
        assertIs<CommandResult.Accepted>(result)
        withTimeout(5_000) { while (graph.repository.state.command?.isFinished != true) delay(10) }
        // the fake cloud does not change status_get → not confirmed, and the write was not repeated
        assertEquals(1, cloud.count("/deviceRequestWriting"))
        assertTrue(graph.repository.state.command!!.isFinished)
    }

    @Test fun stoveNotRespondingIsReported() = runBlocking<Unit> {
        loggedIn()
        graph.repository.refresh()
        graph.settings.update { it.copy(bufferReadTimeoutSeconds = 10) }
        cloud.stoveResponds = false
        val e = runCatching { graph.repository.refresh() }.exceptionOrNull()
        assertIs<StoveException.StoveNotResponding>(e)
        assertTrue(graph.repository.state.offline)
    }

    @Test fun logoutClearsSecrets() = runBlocking<Unit> {
        loggedIn()
        graph.session.logout()
        assertNull(graph.secrets.credentials())
        assertEquals(Session.LoggedOut, graph.repository.state.session)
        // the app id survives the logout (one id per installation)
        assertNotNull(graph.secrets.loadSession()?.appId)
    }
}
