package app.pelletofen.work

import android.content.Intent
import kotlin.test.assertEquals
import org.junit.Before
import org.junit.Test

class SystemEventReceiverTest {
    private val runs = mutableListOf<String>()
    private var ensured = 0

    @Before fun reset() = SystemEventReceiver.resetThrottle()

    private fun send(action: String?, at: Long) = SystemEventReceiver.handle(action, { runs += it }, { ensured++ }, at)

    @Test
    fun `spoofed or unknown actions do nothing`() {
        send("com.evil.SPOOF", 0)
        send(null, 0)
        assertEquals(0, runs.size)
        assertEquals(0, ensured)
    }

    @Test
    fun `boot and time set still schedule`() {
        send(Intent.ACTION_BOOT_COMPLETED, 0)
        send(Intent.ACTION_TIME_CHANGED, SystemEventReceiver.MIN_INTERVAL_MS)
        assertEquals(listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED), runs)
        assertEquals(2, ensured)
    }

    @Test
    fun `repeated broadcasts within a minute are throttled`() {
        repeat(5) { send(Intent.ACTION_BOOT_COMPLETED, it * 1000L) }
        assertEquals(1, runs.size)
    }
}
