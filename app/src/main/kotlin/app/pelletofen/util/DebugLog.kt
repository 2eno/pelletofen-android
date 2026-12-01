package app.pelletofen.util

import android.util.Log
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.db.DebugLogEntity
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.di.ApplicationScope
import java.time.Clock
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Removes credentials and tokens from log text. */
object Redactor {
    private val jwt = Regex("eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]*")
    private val email = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val secretField = Regex("(?i)(\"?(password|token|refresh_token|authorization)\"?\\s*[:=]\\s*)(\"[^\"]*\"|[^,\\s\\}]+)")
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    fun redact(text: String): String = text
        .replace(secretField) { it.groupValues[1] + "***" }
        .replace(jwt, "***jwt***")
        .replace(email, "***@***")
        .replace(uuid, "***uuid***")
}

/**
 * App-internal debug log (opt-in in the settings, exportable). Everything is redacted before
 * it is stored; credentials and tokens never reach the log.
 */
@Singleton
class DebugLog @Inject constructor(
    private val db: Provider<AppDatabase>,
    private val settings: Provider<SettingsRepository>,
    private val clock: Clock,
    @ApplicationScope private val scope: CoroutineScope,
) {
    fun i(message: String) = write("I", message)

    fun w(message: String) = write("W", message)

    fun e(message: String, t: Throwable? = null) = write("E", message + (t?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""))

    /** The whole log as text (already redacted). */
    suspend fun export(): String = db.get().debugLog().all().joinToString("\n") {
        "${java.time.Instant.ofEpochMilli(it.timestamp)} ${it.level} ${it.message}"
    }

    private fun write(level: String, message: String) {
        val text = Redactor.redact(message)
        scope.launch {
            runCatching {
                if (!settings.get().current().debugLog) return@launch
                Log.println(
                    if (level == "E") {
                        Log.ERROR
                    } else if (level == "W") {
                        Log.WARN
                    } else {
                        Log.INFO
                    },
                    TAG,
                    text,
                )
                val dao = db.get().debugLog()
                dao.insert(DebugLogEntity(timestamp = clock.millis(), level = level, message = text))
                dao.trim()
            }
        }
    }

    companion object {
        private const val TAG = "Pelletofen"
    }
}
