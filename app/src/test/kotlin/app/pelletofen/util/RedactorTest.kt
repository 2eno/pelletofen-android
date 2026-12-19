package app.pelletofen.util

import app.pelletofen.TestGraph
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class RedactorTest {
    private val token = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NSJ9.c2lnbmF0dXJl"
    private val email = "max.mustermann@example.com"
    private val deviceId = "a1b2c3d4e5f60718"
    private val serial = "SN12345678X"

    @After
    fun tearDown() = Redactor.forget()

    private val sample =
        "error token=$token user $email device $deviceId serial $serial Authorization: Bearer $token " +
            "id_device: \"$deviceId\" mac 00:1A:2B:3C:4D:5E"

    private fun assertClean(text: String) {
        listOf(token, email, deviceId, serial, "00:1A:2B:3C:4D:5E", "c2lnbmF0dXJl").forEach {
            assertFalse(text.contains(it), "leaked $it in: $text")
        }
    }

    @Test
    fun redactsSecretsAndIdentifiers() {
        Redactor.know(deviceId, serial)
        assertClean(Redactor.redact(sample))
    }

    @Test
    fun redactsPatternsWithoutKnownValues() {
        assertClean(Redactor.redact("$token $email $deviceId 00:1A:2B:3C:4D:5E").replace(serial, ""))
    }

    @Test
    fun truncatesLongMessages() {
        val out = Redactor.redact("x".repeat(5000))
        assertTrue(out.length <= Redactor.MAX_LENGTH + 1)
    }

    @Test
    fun logcatAndInAppLogAreClean() = runBlocking {
        val g = TestGraph()
        g.settings.update { it.copy(debugLog = true) }
        Redactor.know(deviceId, serial)
        ShadowLog.clear()
        g.log.w(sample)
        g.log.e("fail", RuntimeException(sample))
        val deadline = System.currentTimeMillis() + 5000
        while (g.log.export().lines().count { it.isNotBlank() } < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        val exported = g.log.export()
        assertTrue(exported.isNotBlank())
        assertClean(exported)
        val logcat = ShadowLog.getLogs()
        assertTrue(logcat.isNotEmpty())
        logcat.forEach { assertClean(it.msg ?: "") }
    }

    @Test
    fun crashReportIsClean() {
        Redactor.know(deviceId, serial)
        assertClean(CrashReporter.report("main", RuntimeException(sample), fatal = false))
    }
}
