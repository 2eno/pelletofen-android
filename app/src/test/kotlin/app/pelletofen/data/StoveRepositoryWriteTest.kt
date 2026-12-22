package app.pelletofen.data

import app.pelletofen.TestGraph
import app.pelletofen.cloud.FakeCloud
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.command.StoveCommand
import app.pelletofen.data.repo.CommandResult
import app.pelletofen.data.repo.CommandSource
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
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

    private enum class WriteMode { FAIL_500, ACCEPT_WITHOUT_EFFECT }

    @Volatile private var mode = WriteMode.FAIL_500
    private val writeRequests = AtomicInteger()

    @After fun tearDown() {
        graph?.close()
        server.shutdown()
    }

    private fun start(httpBuilder: OkHttpClient.Builder = OkHttpClient.Builder()): TestGraph {
        cloud.readWaitingPolls = 1
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/deviceRequestWriting" -> {
                        writeRequests.incrementAndGet()
                        when (mode) {
                            WriteMode.FAIL_500 -> MockResponse().setResponseCode(500).setBody("{}")
                            // accepted and completed by the stove, but the register keeps its value
                            WriteMode.ACCEPT_WITHOUT_EFFECT -> MockResponse().setResponseCode(200).setBody("""{"idRequest":"wx"}""")
                        }
                    }
                    path == "/deviceJobStatus/wx" -> MockResponse().setResponseCode(200)
                        .setBody("""{"jobAnswerStatus":"completed","jobAnswerData":{"Cmd":"RWMSmaster","Items":[1]}}""")
                    else -> cloud.dispatch(request)
                }
            }
        }
        server.start()
        return TestGraph(cloudUrl = server.url("/").toString(), httpBuilder = httpBuilder).also { graph = it }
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
}
