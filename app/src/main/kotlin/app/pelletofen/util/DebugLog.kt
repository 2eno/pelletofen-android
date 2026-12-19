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

/**
 * Removes credentials, tokens and identifiers (e-mail, device ID, serial, MAC) from log text and
 * shortens long messages (server error texts can echo request data).
 */
object Redactor {
    const val MAX_LENGTH = 300

    private val jwt = Regex("eyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]*")
    private val email = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private const val SECRET_KEYS = "password|token|access_token|refresh_token|authorization|id_device|device_id|deviceid|" +
        "serial|serial_number|mac|id_registers_map"
    private val secretField = Regex("(?i)(\"?($SECRET_KEYS)\"?\\s*[:=]\\s*)(\"[^\"]*\"|[^,\\s\\}]+)")
    private val bearer = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val mac = Regex("(?i)\\b[0-9a-f]{2}([:-])[0-9a-f]{2}(\\1[0-9a-f]{2}){4}\\b")
    private val longHex = Regex("\\b[0-9a-fA-F]{16,}\\b")

    private val known = java.util.concurrent.CopyOnWriteArraySet<String>()

    /** Registers literal values (device ID, serial, e-mail, ...) that must never appear in logs. */
    fun know(vararg values: String?) {
        values.forEach { v -> if (v != null && v.length >= 4) known.add(v) }
    }

    fun forget() = known.clear()

    fun redact(text: String, limit: Int = MAX_LENGTH): String {
        var out = text
        known.sortedByDescending { it.length }.forEach { out = out.replace(it, "***", ignoreCase = true) }
        out = out
            .replace(secretField) { it.groupValues[1] + "***" }
            .replace(bearer) { it.groupValues[1] + "***" }
            .replace(jwt, "***jwt***")
            .replace(email, "***@***")
            .replace(uuid, "***id***")
            .replace(mac, "***mac***")
            .replace(longHex, "***id***")
        return if (out.length > limit) out.take(limit) + "…" else out
    }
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
