package app.pelletofen.util

import android.content.Context
import android.os.Build
import android.util.Log
import app.pelletofen.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant

/**
 * Keeps the last crash (and recent non-fatal background errors) in a local file, so it can be shown
 * and shared after the next start. Contains no credentials (redacted like the debug log).
 */
object CrashReporter {
    private const val DIR = "reports"
    private const val CRASH = "last_crash.txt"
    private const val NON_FATAL = "errors.txt"
    private const val MAX_NON_FATAL_BYTES = 64 * 1024

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { file(app, CRASH).writeText(report(thread.name, error, fatal = true)) }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Errors of background work that must not kill the app. */
    fun recordNonFatal(context: Context, error: Throwable) {
        Log.e("Pelletofen", Redactor.redact("background error: ${error.javaClass.simpleName}: ${error.message}"))
        runCatching {
            val f = file(context.applicationContext, NON_FATAL)
            val text = (if (f.exists()) f.readText() else "") + report(Thread.currentThread().name, error, fatal = false) + "\n"
            f.writeText(text.takeLast(MAX_NON_FATAL_BYTES))
        }
    }

    fun pendingCrash(context: Context): String? = file(context, CRASH).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }

    fun clearCrash(context: Context) {
        file(context, CRASH).delete()
    }

    fun nonFatalErrors(context: Context): String? = file(context, NON_FATAL).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }

    fun clearNonFatal(context: Context) {
        file(context, NON_FATAL).delete()
    }

    private fun file(context: Context, name: String): File = File(File(context.filesDir, DIR).apply { mkdirs() }, name)

    fun report(threadName: String, error: Throwable, fatal: Boolean): String {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        return Redactor.redact(
            buildString {
                appendLine(if (fatal) "=== Pelletofen crash ===" else "=== Pelletofen error ===")
                appendLine("time: ${Instant.now()}")
                appendLine("app: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})")
                appendLine("android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), device: ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("thread: $threadName")
                append(trace)
            },
            limit = Int.MAX_VALUE,
        )
    }
}
