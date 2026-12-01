package app.pelletofen.ui

import androidx.compose.ui.test.junit4.ComposeContentTestRule

/**
 * Waits in real time (Robolectric's compose clock is virtual, but repository work runs on real
 * background threads).
 */
fun ComposeContentTestRule.waitReal(timeoutMillis: Long = 5_000, message: () -> String = { "condition not met" }, condition: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMillis
    while (System.currentTimeMillis() < end) {
        waitForIdle()
        if (condition()) return
        Thread.sleep(20)
    }
    waitForIdle()
    if (!condition()) throw AssertionError(message())
}
