package app.pelletofen.data.settings

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class TemperatureUnit { CELSIUS, FAHRENHEIT }

/** Notification types, each with its own channel and switch. */
enum class NotificationType { ALARM, PELLETS, IGNITION, OFFLINE, SCHEDULE_FAILED }

data class AppSettings(
    val demoMode: Boolean = false,
    val baseUrl: String = DEFAULT_BASE_URL,
    val customerCode: String = DEFAULT_CUSTOMER_CODE,
    val brandId: String = DEFAULT_BRAND_ID,
    /** Automatic refresh in the foreground; 0 = manual only. */
    val pollIntervalMinutes: Int = 5,
    val backgroundMonitoring: Boolean = true,
    val language: String = "ENG",
    val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val selectedDeviceKey: String? = null,
    /** Missed schedule actions are executed late if at most this many minutes old. */
    val catchUpMinutes: Int = 30,
    val expertMode: Boolean = false,
    val eepromDailyLimit: Int = 20,
    val schedulesPaused: Boolean = false,
    val enabledNotifications: Set<NotificationType> = NotificationType.entries.toSet(),
    val debugLog: Boolean = false,
    val bufferReadTimeoutSeconds: Int = 30,
    val notificationPromptShown: Boolean = false,
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://stufepelletitalia.agua-iot.com"
        const val DEFAULT_CUSTOMER_CODE = "015142"
        const val DEFAULT_BRAND_ID = "1"
        val POLL_INTERVALS = listOf(0, 1, 2, 5, 10, 15, 30, 60)

        /** Only https URLs without credentials are accepted as base URL. */
        fun isValidBaseUrl(url: String): Boolean {
            val u = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
            return u.scheme.equals("https", ignoreCase = true) && !u.host.isNullOrBlank() && u.userInfo == null
        }
    }
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = SettingsRepository.corruptionHandler,
)

@Singleton
class SettingsRepository private constructor(private val store: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.dataStore)

    private object Keys {
        val demo = booleanPreferencesKey("demo_mode")
        val baseUrl = stringPreferencesKey("base_url")
        val customerCode = stringPreferencesKey("customer_code")
        val brandId = stringPreferencesKey("brand_id")
        val poll = intPreferencesKey("poll_minutes")
        val background = booleanPreferencesKey("background_monitoring")
        val language = stringPreferencesKey("language")
        val unit = stringPreferencesKey("temperature_unit")
        val theme = stringPreferencesKey("theme")
        val dynamic = booleanPreferencesKey("dynamic_color")
        val device = stringPreferencesKey("selected_device")
        val catchUp = intPreferencesKey("catch_up_minutes")
        val expert = booleanPreferencesKey("expert_mode")
        val eeprom = intPreferencesKey("eeprom_limit")
        val paused = booleanPreferencesKey("schedules_paused")
        val notifications = stringSetPreferencesKey("notifications")
        val debug = booleanPreferencesKey("debug_log")
        val bufferTimeout = intPreferencesKey("buffer_timeout")
        val notificationPrompt = booleanPreferencesKey("notification_prompt")
    }

    val settings: Flow<AppSettings> = store.data.map(::fromPrefs)

    private fun fromPrefs(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            demoMode = p[Keys.demo] ?: d.demoMode,
            baseUrl = p[Keys.baseUrl] ?: d.baseUrl,
            customerCode = p[Keys.customerCode] ?: d.customerCode,
            brandId = p[Keys.brandId] ?: d.brandId,
            pollIntervalMinutes = p[Keys.poll] ?: d.pollIntervalMinutes,
            backgroundMonitoring = p[Keys.background] ?: d.backgroundMonitoring,
            language = p[Keys.language] ?: d.language,
            temperatureUnit = p[Keys.unit]?.let { runCatching { TemperatureUnit.valueOf(it) }.getOrNull() } ?: d.temperatureUnit,
            themeMode = p[Keys.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.themeMode,
            dynamicColor = p[Keys.dynamic] ?: d.dynamicColor,
            selectedDeviceKey = p[Keys.device],
            catchUpMinutes = p[Keys.catchUp] ?: d.catchUpMinutes,
            expertMode = p[Keys.expert] ?: d.expertMode,
            eepromDailyLimit = p[Keys.eeprom] ?: d.eepromDailyLimit,
            schedulesPaused = p[Keys.paused] ?: d.schedulesPaused,
            enabledNotifications = p[Keys.notifications]
                ?.mapNotNull { runCatching { NotificationType.valueOf(it) }.getOrNull() }
                ?.toSet() ?: d.enabledNotifications,
            debugLog = p[Keys.debug] ?: d.debugLog,
            bufferReadTimeoutSeconds = p[Keys.bufferTimeout] ?: d.bufferReadTimeoutSeconds,
            notificationPromptShown = p[Keys.notificationPrompt] ?: d.notificationPromptShown,
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { p ->
            val s = transform(fromPrefs(p))
            p[Keys.demo] = s.demoMode
            p[Keys.baseUrl] = s.baseUrl.trim().trimEnd('/')
            p[Keys.customerCode] = s.customerCode.trim()
            p[Keys.brandId] = s.brandId.trim()
            p[Keys.poll] = s.pollIntervalMinutes
            p[Keys.background] = s.backgroundMonitoring
            p[Keys.language] = s.language
            p[Keys.unit] = s.temperatureUnit.name
            p[Keys.theme] = s.themeMode.name
            p[Keys.dynamic] = s.dynamicColor
            if (s.selectedDeviceKey != null) p[Keys.device] = s.selectedDeviceKey else p.remove(Keys.device)
            p[Keys.catchUp] = s.catchUpMinutes.coerceIn(0, 240)
            p[Keys.expert] = s.expertMode
            p[Keys.eeprom] = s.eepromDailyLimit.coerceIn(1, 100)
            p[Keys.paused] = s.schedulesPaused
            p[Keys.notifications] = s.enabledNotifications.map { it.name }.toSet()
            p[Keys.debug] = s.debugLog
            p[Keys.bufferTimeout] = s.bufferReadTimeoutSeconds.coerceIn(10, 120)
            p[Keys.notificationPrompt] = s.notificationPromptShown
        }
    }

    companion object {
        /**
         * Replaces an unreadable settings file. The pause state is lost with it, so schedules stay
         * paused until the user resumes them; otherwise a paused schedule could switch the stove on.
         * Logs through Logcat only: [app.pelletofen.util.DebugLog] reads the settings itself.
         */
        internal val corruptionHandler = ReplaceFileCorruptionHandler { e ->
            Log.w("Pelletofen", "settings reset, schedules paused: ${e.javaClass.simpleName}")
            preferencesOf(Keys.paused to true)
        }

        /** For tests: a repository backed by any DataStore. */
        fun forTesting(store: DataStore<Preferences>) = SettingsRepository(store)
    }
}
