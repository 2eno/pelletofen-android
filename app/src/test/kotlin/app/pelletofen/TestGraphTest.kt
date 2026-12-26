package app.pelletofen

import java.util.concurrent.CountDownLatch
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TestGraphTest {
    /** Work still running at teardown would hit the closed database and fail whichever test runs next. */
    @Test fun closeWaitsForRunningWork() {
        val graph = TestGraph()
        val started = CountDownLatch(1)
        val job = graph.scope.launch {
            started.countDown()
            Thread.sleep(200) // blocking, so cancellation cannot interrupt it
        }
        started.await()
        graph.close()
        assertTrue(job.isCompleted)
    }
}
