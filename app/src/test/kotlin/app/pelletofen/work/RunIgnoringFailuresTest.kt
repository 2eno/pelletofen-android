package app.pelletofen.work

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test

class RunIgnoringFailuresTest {
    @Test
    fun `cancellation is rethrown and not logged`() {
        val logged = mutableListOf<String>()
        assertFailsWith<CancellationException> {
            runBlocking {
                runIgnoringFailures("x", { m, _ -> logged += m }) { throw CancellationException("stop") }
            }
        }
        assertTrue(logged.isEmpty())
    }

    @Test
    fun `cancelling the coroutine during the call stops the caller`() = runBlocking {
        var continued = false
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            runIgnoringFailures("x", { _, _ -> }) { delay(60_000) }
            continued = true
        }
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertTrue(!continued)
    }

    @Test
    fun `other exceptions are logged and ignored`() = runBlocking {
        val logged = mutableListOf<Pair<String, Throwable>>()
        runIgnoringFailures("boom", { m, t -> logged += m to t }) { throw IOException("net") }
        assertEquals(1, logged.size)
        assertEquals("boom", logged[0].first)
        assertTrue(logged[0].second is IOException)
    }
}
