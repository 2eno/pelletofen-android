package app.pelletofen.data

import app.pelletofen.MutableClock
import app.pelletofen.TestGraph
import app.pelletofen.cloud.FakeCloud
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.CommandRejected
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.core.schedule.ScheduleAction
import app.pelletofen.core.schedule.ScheduleEntry
import app.pelletofen.core.stove.StoveState
import app.pelletofen.data.repo.CommandResult
import app.pelletofen.data.repo.CommandSource
import app.pelletofen.data.repo.Session
import app.pelletofen.data.schedule.ExecResult
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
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

    @Test fun manualTurnOnSeesAnAlarmRaisedAfterTheLastRead() = runBlocking<Unit> {
        loggedIn()
        cloud.buffer[33] = 0 // status_get OFF
        assertTrue(graph.repository.refresh().canTurnOn)
        cloud.buffer[33] = 8 // status_get ALARM, the app has not read it yet
        val result = graph.repository.execute(StoveCommand.TurnOn)
        assertIs<CommandResult.Rejected>(result)
        assertEquals(CommandRejected.Reason.ALARM_ACTIVE, result.reason.reason)
        assertEquals(0, cloud.count("/deviceRequestWriting"))
    }

    @Test fun manualTurnOffSendsNothingIfTheReadFails() = runBlocking<Unit> {
        loggedIn()
        graph.repository.refresh() // the cached state would allow switching off
        cloud.droppedStatusPolls = Int.MAX_VALUE
        val result = graph.repository.execute(StoveCommand.TurnOff)
        assertIs<CommandResult.Failed>(result)
        assertEquals(0, cloud.count("/deviceRequestWriting"))
    }

    @Test fun manualTurnOffDoesNotReuseAReadAlreadyInFlight() = runBlocking<Unit> {
        loggedIn()
        graph.repository.refresh()
        val before = cloud.count("/deviceGetBufferReading")
        cloud.readWaitingPolls = 20
        val earlier = async { graph.repository.refresh() }
        withTimeout(5_000) { while (cloud.count("/deviceGetBufferReading") == before) delay(5) }
        graph.repository.execute(StoveCommand.TurnOff, awaitConfirmation = false)
        earlier.await()
        // the earlier read plus one that started after the command (confirmation reads may follow)
        val reads = cloud.requests.map { it.path.orEmpty() }
        val beforeWrite = reads.take(reads.indexOf("/deviceRequestWriting")).count { it == "/deviceGetBufferReading" }
        assertEquals(before + 2, beforeWrite)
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

    @Test fun scheduleLogsWhyOnIsNotPossibleWithoutOnValue() = runBlocking<Unit> {
        cloud.registersBody = cloud.registersJson.replace(Regex("\"description\"\\s*:\\s*\"ON\""), "\"description\": \"-\"")
        cloud.buffer[33] = 0 // status_get OFF
        val zone = ZoneId.of("Europe/Berlin")
        val clock = MutableClock(LocalDateTime.parse("2026-11-30T05:50").atZone(zone).toInstant(), zone)
        graph.close()
        graph = TestGraph(cloudUrl = server.url("/").toString(), clock = clock)
        loggedIn()
        val deviceKey = graph.repository.state.selectedKey!!
        graph.repository.refresh(deviceKey)
        graph.runner.run() // the first run only sets the checkpoint
        val profile = graph.schedules.addProfile(deviceKey, "Test")
        graph.schedules.saveEntry(
            ScheduleEntry(0, profile, DayOfWeek.entries.toSet(), LocalTime.of(6, 0), listOf(ScheduleAction.Power(true))),
        )
        clock.now = LocalDateTime.parse("2026-11-30T06:00:20").atZone(zone).toInstant()
        graph.runner.run()
        val row = graph.db.log().recent(deviceKey).single()
        assertEquals(ExecResult.SKIPPED.name, row.result)
        assertEquals("on not supported: the register map defines no ON value", row.message)
        assertEquals(0, cloud.count("/deviceRequestWriting"))
    }
}
