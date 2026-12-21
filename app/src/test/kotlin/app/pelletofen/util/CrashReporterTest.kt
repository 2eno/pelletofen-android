package app.pelletofen.util

import android.os.Build
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests for [CrashReporter]: redaction, size cap, round-trip, and write failures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class CrashReporterTest {

    private companion object {
        private const val FAKE_EMAIL = "max.mustermann@example.com"
        private const val FAKE_TOKEN = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.c2lnbmF0dXJl"
        private const val FAKE_DEVICE_ID = "a1b2c3d4e5f60718"
        private const val FAKE_SERIAL = "SN12345678X"
        private const val FAKE_MAC = "00:1A:2B:3C:4D:5E"
        private const val FAKE_USER_AGENT = "test-agent"
    }

    private val context = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        Redactor.forget()
        val reportsDir = File(context.filesDir, "reports")
        reportsDir.deleteRecursively()
    }

    /** Ensures the reports directory exists so manual file writes don't fail. */
    private fun ensureReportsDir(): File {
        val dir = File(context.filesDir, "reports")
        dir.mkdirs()
        return dir
    }

    // ── (1) report() redaction ────────────────────────────────────────────

    @Test
    fun reportRedactsAllSecrets() {
        Redactor.know(FAKE_DEVICE_ID, FAKE_SERIAL, FAKE_TOKEN)
        val ex = RuntimeException(
            "Device $FAKE_DEVICE_ID serial $FAKE_SERIAL token=$FAKE_TOKEN " +
                "mac=$FAKE_MAC user $FAKE_EMAIL agent=$FAKE_USER_AGENT",
        )
        val text = CrashReporter.report("main", ex, fatal = true)

        assertFalse("email leaked", text.contains(FAKE_EMAIL))
        assertFalse("token leaked", text.contains(FAKE_TOKEN))
        assertFalse("device id leaked", text.contains(FAKE_DEVICE_ID))
        assertFalse("serial leaked", text.contains(FAKE_SERIAL))
        assertFalse("mac leaked", text.contains(FAKE_MAC))
    }

    // ── (2) recordNonFatal() size cap ─────────────────────────────────────

    @Test
    fun recordNonFatalKeepsAtOrBelow64KiB() {
        val large = "X".repeat(2048) // ~2 KB per call plus header
        repeat(100) {
            CrashReporter.recordNonFatal(context, RuntimeException(large))
        }
        val file = File(context.filesDir, "reports/errors.txt")
        assertTrue("file should exist", file.exists())
        val bytes = file.readBytes().size
        assertTrue("errors.txt is $bytes bytes, must be <= 64 KiB", bytes <= 64 * 1024)
    }

    @Test
    fun recordNonFatalKeepsNewestEntries() {
        val cap = 64 * 1024
        repeat(200) {
            CrashReporter.recordNonFatal(context, RuntimeException("fill-$it"))
        }
        val file = File(context.filesDir, "reports/errors.txt")
        val text = file.readText()

        // Oldest entries ("fill-0") should be gone
        assertFalse("oldest entry should be evicted", text.contains("fill-0"))
        // Newest entries should be present
        assertTrue("newest entry should survive", text.contains("fill-199"))
        // Size must still be within limits
        assertTrue("file exceeds 64 KiB: ${file.readBytes().size} bytes", file.readBytes().size <= cap)
    }

    // ── (3) pendingCrash / clearCrash / nonFatalErrors / clearNonFatal ───

    @Test
    fun pendingCrashReturnsNullWhenMissing() {
        assertNull(CrashReporter.pendingCrash(context))
    }

    @Test
    fun pendingCrashRoundTrip() {
        val dir = ensureReportsDir()
        File(dir, "last_crash.txt").writeText("=== Pelletofen crash ===\ntest content\n")

        val result = CrashReporter.pendingCrash(context)
        assertNotNull("should have crash content", result)
        assertEquals("=== Pelletofen crash ===\ntest content\n", result)

        CrashReporter.clearCrash(context)
        assertNull("should be null after clear", CrashReporter.pendingCrash(context))
    }

    @Test
    fun pendingCrashReturnsNullForBlankFile() {
        ensureReportsDir()
        File(context.filesDir, "reports/last_crash.txt").writeText("")

        assertNull("blank file should return null", CrashReporter.pendingCrash(context))
    }

    @Test
    fun nonFatalErrorsReturnsNullWhenMissing() {
        assertNull(CrashReporter.nonFatalErrors(context))
    }

    @Test
    fun nonFatalErrorsRoundTrip() {
        CrashReporter.recordNonFatal(context, RuntimeException("first"))
        CrashReporter.recordNonFatal(context, RuntimeException("second"))

        val result = CrashReporter.nonFatalErrors(context)
        assertNotNull("should have non-fatal errors", result)
        assertTrue("should contain second", result!!.contains("second"))

        CrashReporter.clearNonFatal(context)
        assertNull("should be null after clear", CrashReporter.nonFatalErrors(context))
    }

    @Test
    fun nonFatalErrorsReturnsNullForBlankFile() {
        ensureReportsDir()
        File(context.filesDir, "reports/errors.txt").writeText("")

        assertNull("blank file should return null", CrashReporter.nonFatalErrors(context))
    }

    // ── (4) recordNonFatal does not throw when directory is blocked ──────

    @Test
    fun recordNonFatalDoesNotThrowWhenReportsDirBlocked() {
        val reportsDir = File(context.filesDir, "reports")
        reportsDir.mkdirs()

        // Place a regular file at the path where the directory should be.
        // First delete the directory, then create a regular file in its place.
        reportsDir.deleteRecursively()
        reportsDir.createNewFile() // now reportsDir is a regular file, not a directory

        var threw = false
        try {
            CrashReporter.recordNonFatal(context, RuntimeException("blocked"))
        } catch (_: Exception) {
            threw = true
        }
        assertFalse("recordNonFatal threw when reports dir is a regular file", threw)
    }
}
