package app.pelletofen.data

import app.pelletofen.TestGraph
import app.pelletofen.cloud.FakeCloud
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.data.repo.CommandProgress
import app.pelletofen.data.repo.CommandResult
import app.pelletofen.data.repo.CommandSource
import app.pelletofen.data.repo.RepositoryTiming
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A write that fails, times out or is never confirmed must be sent exactly once (no automatic retry). */
@RunWith(RobolectricTestRunner::class)
class StoveRepositoryWriteTest {
    private val server = MockWebServer()
    private val cloud = FakeCloud { System.currentTimeMillis() / 1000 }
    private var graph: TestGraph? = null

    private enum class WriteMode { FAIL_500, ACCEPT_WITHOUT_EFFECT, ACCEPT }

    @Volatile private var mode = WriteMode.FAIL_500
    private val writeRequests = AtomicInteger()

    /** While set, every buffer reading waits for one permit. */
    @Volatile private var readGate: Semaphore? = null
    private val heldReads = AtomicInteger()

    @After fun tearDown() {
        readGate?.release(100)
        graph?.close()
        server.shutdown()
    }

    private fun start(httpBuilder: OkHttpClient.Builder = OkHttpClient.Builder(), timing: RepositoryTiming = TestGraph.FAST): TestGraph {
        cloud.readWaitingPolls = 1
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/deviceGetBufferReading" && readGate != null -> {
                        val gate = readGate
                        heldReads.incrementAndGet()
                        gate?.tryAcquire(10, TimeUnit.SECONDS)
                        cloud.dispatch(request)
                    }
                    path == "/deviceRequestWriting" -> {
                        writeRequests.incrementAndGet()
                        when (mode) {
                            WriteMode.FAIL_500 -> MockResponse().setResponseCode(500).setBody("{}")
                            // accepted and completed by the stove, but the register keeps its value
                            WriteMode.ACCEPT_WITHOUT_EFFECT -> MockResponse().setResponseCode(200).setBody("""{"idRequest":"wx"}""")
                            WriteMode.ACCEPT -> cloud.dispatch(request)
                        }
                    }
                    path == "/deviceJobStatus/wx" -> MockResponse().setResponseCode(200)
                        .setBody("""{"jobAnswerStatus":"completed","jobAnswerData":{"Cmd":"RWMSmaster","Items":[1]}}""")
                    else -> cloud.dispatch(request)
                }
            }
        }
        server.start()
        return TestGraph(cloudUrl = server.url("/").toString(), httpBuilder = httpBuilder, timing = timing).also { graph = it }
    }

    private suspend fun TestGraph.loggedInAndRead() {
        session.login(cloud.email, cloud.password)
        withTimeout(10_000) { while (repository.state.devices.isEmpty()) delay(20) }
        repository.refresh()
    }

    @Test fun writeFailingWithHttp500IsSentOnce() = runBlocking<Unit> {
        mode = WriteMode.FAIL_500
        val g = start()
        g.loggedInAndRead()
        val result = g.repository.execute(StoveCommand.SetValue("temp_water_set", BigDecimal(70)), source = CommandSource.SCHEDULE)
        assertIs<CommandResult.Failed>(result)
        assertIs<StoveException.Http>(result.error)
        assertEquals(1, writeRequests.get())
    }

    @Test fun writeTimingOutIsSentOnce() = runBlocking<Unit> {
        val attempts = AtomicInteger()
        val g = start(
            OkHttpClient.Builder().addNetworkInterceptor(
                Interceptor { chain ->
                    if (chain.request().url.encodedPath == "/deviceRequestWriting") {
                        attempts.incrementAndGet()
                        throw SocketTimeoutException("timeout")
                    }
                    chain.proceed(chain.request())
                },
            ),
        )
        g.loggedInAndRead()
        val result = g.repository.execute(StoveCommand.SetValue("temp_water_set", BigDecimal(70)), source = CommandSource.SCHEDULE)
        assertIs<CommandResult.Failed>(result)
        assertIs<StoveException.Network>(result.error)
        assertEquals(1, attempts.get(), "network attempts for the write")
        assertEquals(0, writeRequests.get(), "the request never reached the server")
    }

    @Test fun acceptedButUnconfirmedWriteIsSentOnceWithSeveralReads() = runBlocking<Unit> {
        mode = WriteMode.ACCEPT_WITHOUT_EFFECT
        val g = start()
        g.loggedInAndRead()
        val readsBefore = cloud.count("/deviceGetBufferReading")
        val result = g.repository.execute(StoveCommand.SetValue("temp_water_set", BigDecimal(70)), source = CommandSource.SCHEDULE)
        assertIs<CommandResult.Unconfirmed>(result)
        assertEquals(1, writeRequests.get())
        assertTrue(cloud.count("/deviceGetBufferReading") - readsBefore >= 2, "confirmation reads several times")
    }

    /** Long enough for the next command to finish before the confirmation of the previous one reads. */
    private val slowConfirm = TestGraph.FAST.copy(firstConfirmDelay = Duration.ofMillis(700))

    private fun water(value: Int) = StoveCommand.SetValue("temp_water_set", BigDecimal(value))

    private fun TestGraph.activeJobs() = scope.coroutineContext.job.children.filter { it.isActive }.toSet()

    /** Runs a UI command that is accepted and returns the jobs that confirm it in the background. */
    private suspend fun TestGraph.acceptedCommand(command: StoveCommand): Set<Job> {
        mode = WriteMode.ACCEPT
        val before = activeJobs()
        assertIs<CommandResult.Accepted>(repository.execute(command))
        return (activeJobs() - before).also { assertTrue(it.isNotEmpty(), "confirmation is running") }
    }

    private suspend fun Set<Job>.joinWithTimeout() = withTimeout(10_000) { joinAll() }

    private suspend fun awaitUntil(condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(10) }

    @Test fun confirmationOfAnOlderCommandDoesNotReplaceTheCommandBeingSent() = runBlocking<Unit> {
        val g = start()
        g.loggedInAndRead()
        val gate = Semaphore(0)
        readGate = gate
        val older = g.acceptedCommand(water(70))
        awaitUntil { heldReads.get() == 1 } // the confirmation is reading
        val newer = async { g.repository.execute(StoveCommand.TurnOff) }
        awaitUntil { g.repository.state.command?.command == StoveCommand.TurnOff }
        gate.release() // lets the older confirmation finish; the read for 'off' stays held
        older.joinWithTimeout()
        assertEquals(StoveCommand.TurnOff, g.repository.state.command?.command)
        assertEquals(CommandProgress.Phase.SENDING, g.repository.state.command?.phase)
        assertEquals(1, writeRequests.get())
        readGate = null
        gate.release(100)
        newer.await()
    }

    @Test fun errorOfAFailedCommandStaysAfterTheOlderConfirmation() = runBlocking<Unit> {
        val g = start(timing = slowConfirm)
        g.loggedInAndRead()
        val older = g.acceptedCommand(water(70))
        mode = WriteMode.FAIL_500
        assertIs<CommandResult.Failed>(g.repository.execute(water(68)))
        older.joinWithTimeout()
        assertEquals(water(68), g.repository.state.command?.command)
        assertEquals(CommandProgress.Phase.FAILED, g.repository.state.command?.phase)
        assertIs<StoveException.Http>(g.repository.state.command?.error)
        assertEquals(2, writeRequests.get())
    }

    @Test fun rejectionStaysAfterTheOlderConfirmation() = runBlocking<Unit> {
        val g = start(timing = slowConfirm)
        g.loggedInAndRead()
        val older = g.acceptedCommand(water(70))
        assertIs<CommandResult.Rejected>(g.repository.execute(water(500)))
        older.joinWithTimeout()
        assertEquals(water(500), g.repository.state.command?.command)
        assertEquals(CommandProgress.Phase.REJECTED, g.repository.state.command?.phase)
        assertEquals(1, writeRequests.get())
    }

    @Test fun dismissedStatusDoesNotReappear() = runBlocking<Unit> {
        val g = start(timing = slowConfirm)
        g.loggedInAndRead()
        val confirmation = g.acceptedCommand(water(70))
        g.repository.clearCommand()
        confirmation.joinWithTimeout()
        assertNull(g.repository.state.command)
        assertEquals(1, writeRequests.get())
    }

    @Test fun confirmationCancelledDuringItsLastReadReportsNothing() = runBlocking<Unit> {
        val g = start(timing = TestGraph.FAST.copy(uiConfirmAttempts = 1))
        g.loggedInAndRead()
        readGate = Semaphore(0)
        val confirmation = g.acceptedCommand(water(70))
        awaitUntil { heldReads.get() == 1 }
        g.scope.coroutineContext.job.cancel()
        confirmation.joinWithTimeout()
        assertEquals(CommandProgress.Phase.ACCEPTED, g.repository.state.command?.phase)
        assertEquals(1, writeRequests.get())
    }
}
