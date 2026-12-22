package app.pelletofen.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.pelletofen.data.settings.NotificationType
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.data.settings.ThemeMode
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {

    private val tmpDir = Files.createTempDirectory("pelletofen-settings-test").toFile()
    private val job: Job = SupervisorJob()
    private val storeFile = File(tmpDir, "settings.preferences_pb")
    private val store = PreferenceDataStoreFactory.create(scope = kotlinx.coroutines.CoroutineScope(job + Dispatchers.Default)) { storeFile }
    private lateinit var repo: SettingsRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.IO)
        repo = SettingsRepository.forTesting(store)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        job.cancel()
        tmpDir.deleteRecursively()
    }

    @Test
    fun defaultsOnEmptyStore() = runTest {
        val s = repo.current()
        assertEquals(false, s.demoMode)
        assertEquals("https://stufepelletitalia.agua-iot.com", s.baseUrl)
        assertEquals("015142", s.customerCode)
        assertEquals("1", s.brandId)
        assertEquals(5, s.pollIntervalMinutes)
        assertEquals(true, s.backgroundMonitoring)
        assertEquals("ENG", s.language)
        assertEquals(TemperatureUnit.CELSIUS, s.temperatureUnit)
        assertEquals(ThemeMode.SYSTEM, s.themeMode)
        assertEquals(true, s.dynamicColor)
        assertEquals(null, s.selectedDeviceKey)
        assertEquals(30, s.catchUpMinutes)
        assertEquals(false, s.expertMode)
        assertEquals(20, s.eepromDailyLimit)
        assertEquals(false, s.schedulesPaused)
        assertEquals(NotificationType.entries.toSet(), s.enabledNotifications)
        assertEquals(false, s.debugLog)
        assertEquals(30, s.bufferReadTimeoutSeconds)
        assertEquals(false, s.notificationPromptShown)
    }

    @Test
    fun roundTripEnumSettings() = runTest {
        repo.update { it.copy(temperatureUnit = TemperatureUnit.FAHRENHEIT, themeMode = ThemeMode.DARK) }
        val s = repo.current()
        assertEquals(TemperatureUnit.FAHRENHEIT, s.temperatureUnit)
        assertEquals(ThemeMode.DARK, s.themeMode)

        // Revert and verify defaults reappear
        repo.update {
            it.copy(temperatureUnit = TemperatureUnit.CELSIUS, themeMode = ThemeMode.LIGHT)
        }
        val s2 = repo.current()
        assertEquals(TemperatureUnit.CELSIUS, s2.temperatureUnit)
        assertEquals(ThemeMode.LIGHT, s2.themeMode)
    }

    @Test
    fun roundTripStringAndIntSettings() = runTest {
        repo.update {
            it.copy(
                baseUrl = "https://custom.example.com/api/",
                customerCode = "999999",
                brandId = "42",
                language = "DEU",
                pollIntervalMinutes = 10,
            )
        }
        val s = repo.current()
        // Trailing slash is trimmed by update()
        assertEquals("https://custom.example.com/api", s.baseUrl)
        assertEquals("999999", s.customerCode)
        assertEquals("42", s.brandId)
        assertEquals("DEU", s.language)
        assertEquals(10, s.pollIntervalMinutes)
    }

    @Test
    fun roundTripBooleanAndOptionalSettings() = runTest {
        repo.update {
            it.copy(
                demoMode = true,
                backgroundMonitoring = false,
                selectedDeviceKey = "device-123",
                expertMode = true,
                dynamicColor = false,
            )
        }
        val s = repo.current()
        assertEquals(true, s.demoMode)
        assertEquals(false, s.backgroundMonitoring)
        assertEquals("device-123", s.selectedDeviceKey)
        assertEquals(true, s.expertMode)
        assertEquals(false, s.dynamicColor)

        // Clear selected device
        repo.update { it.copy(selectedDeviceKey = null) }
        val s2 = repo.current()
        assertEquals(null, s2.selectedDeviceKey)
    }

    @Test
    fun coercedIntsClampToRange() = runTest {
        repo.update {
            it.copy(catchUpMinutes = -5, eepromDailyLimit = 0, bufferReadTimeoutSeconds = 5)
        }
        val s = repo.current()
        assertEquals(0, s.catchUpMinutes)
        assertEquals(1, s.eepromDailyLimit)
        assertEquals(10, s.bufferReadTimeoutSeconds)

        // Upper bounds
        repo.update {
            it.copy(
                catchUpMinutes = 999,
                eepromDailyLimit = 999,
                bufferReadTimeoutSeconds = 999,
            )
        }
        val s2 = repo.current()
        assertEquals(240, s2.catchUpMinutes)
        assertEquals(100, s2.eepromDailyLimit)
        assertEquals(120, s2.bufferReadTimeoutSeconds)
    }

    @Test
    fun invalidStoredNotificationsAreSkipped() = runTest {
        // Start with a valid set
        repo.update { it.copy(enabledNotifications = setOf(NotificationType.ALARM)) }
        assertEquals(setOf(NotificationType.ALARM), repo.current().enabledNotifications)

        // Inject a corrupt notification set via the raw store — NotificationType names
        // plus garbage that won't parse. mapNotNull in fromPrefs will skip unparseable ones.
        store.edit { prefs ->
            prefs[stringSetPreferencesKey("notifications")] = setOf(
                "ALARM",
                "GARBAGE_NOTIF",
                "UNKNOWN_TYPE",
            )
        }

        // Only ALARM survives; invalid entries are silently dropped
        val s = repo.current()
        assertEquals(setOf(NotificationType.ALARM), s.enabledNotifications)
    }

    @Test
    fun invalidStoredThemeModeFallbacksToDefault() = runTest {
        // Write a valid theme, then inject a non-existent enum value
        repo.update { it.copy(themeMode = ThemeMode.LIGHT) }
        assertEquals(ThemeMode.LIGHT, repo.current().themeMode)

        store.edit { prefs ->
            prefs[stringPreferencesKey("theme")] = "BROKEN_THEME"
        }

        val s = repo.current()
        assertEquals(ThemeMode.SYSTEM, s.themeMode)
    }

    @Test
    fun invalidStoredTemperatureUnitFallbacksToDefault() = runTest {
        repo.update { it.copy(temperatureUnit = TemperatureUnit.CELSIUS) }
        assertEquals(TemperatureUnit.CELSIUS, repo.current().temperatureUnit)

        store.edit { prefs ->
            prefs[stringPreferencesKey("temperature_unit")] = "NOT_A_UNIT"
        }

        val s = repo.current()
        assertEquals(TemperatureUnit.CELSIUS, s.temperatureUnit)
    }
}
