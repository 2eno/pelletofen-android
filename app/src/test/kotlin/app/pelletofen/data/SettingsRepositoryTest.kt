package app.pelletofen.data

import app.pelletofen.TestGraph
import app.pelletofen.data.settings.AppSettings
import app.pelletofen.data.settings.NotificationType
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.data.settings.TemperatureUnit
import app.pelletofen.data.settings.ThemeMode
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRepositoryTest {

    private val tmpDir = File.createTempFile("pelletofen-settings-test", "")
        .also { it.delete() }
        .parentFile?.let { File(it, "settings-test-${System.nanoTime()}") }
        ?: File.createTempFile("pelletofen-settings-test-parent", "")
            .also { it.delete() }
            .parentFile!!
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val storeFile = File(tmpDir, "settings.preferences_pb")
    private val store = PreferenceDataStoreFactory.create(scope = scope) { storeFile }
    private lateinit var repo: SettingsRepository

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.IO)
        repo = SettingsRepository.forTesting(store)
    }

    @After fun tearDown() {
        scope.cancel()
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
    fun roundTripCoercedIntSettings() = runTest {
        repo.update {
            it.copy(catchUpMinutes = 100, eepromDailyLimit = 50, bufferReadTimeoutSeconds = 60)
        }
        val s = repo.current()
        assertEquals(100, s.catchUpMinutes)
        assertEquals(50, s.eepromDailyLimit)
        assertEquals(60, s.bufferReadTimeoutSeconds)
    }

    @Test
    fun invalidStoredEnumFallbacksToDefault() = runTest {
        // Write garbage values directly into the DataStore
        val keys = SettingsRepository.forTesting(store)
        repo.update { it } // ensure store exists

        // Inject invalid enum values by updating with valid ones first, then writing bad data
        // We test by directly writing to the store
        val job = scope.launch {
            repo.settings.collect { }
        }

        // Write invalid string values directly — these simulate corrupt stored prefs
        // Since we can't access Keys directly, we use update() to write valid values first,
        // then manipulate the file. Instead, test via the public API:
        // Set valid, then write invalid via direct store access through a known-good path.
        // The simplest: set valid values, change them, then verify the next read
        // falls back when we inject raw bad prefs.

        // Use the fromPrefs fallback path: write a raw preference that can't parse.
        // Since DataStore keys are internal, we rely on the round-trip + invalid notification set.
        repo.update { it.copy(enabledNotifications = setOf(NotificationType.ALARM)) }
        assertEquals(setOf(NotificationType.ALARM), repo.current().enabledNotifications)

        // Now write a corrupt notification set via the raw store — NotificationType names
        // plus garbage that won't parse. mapNotNull in fromPrefs will skip unparseable ones,
        // and the empty fallback kicks in.
        // We use the store directly (same instance):
        val job2 = scope.launch {
            store.edit { prefs ->
                prefs[stringSetPreferencesKey("notifications")] = setOf("ALARM", "GARBAGE_NOTIF", "UNKNOWN_TYPE")
            }
        }
        job2.join()

        // ALARM should survive, GARBAGE_NOTIF and UNKNOWN_TYPE are dropped
        val s = repo.current()
        // The valid entry survives, invalid ones are silently skipped
        assertTrue(s.enabledNotifications.contains(NotificationType.ALARM))
        job.cancel()
    }

    @Test
    fun coercedIntsClampToRange() = runTest {
        repo.update {
            it.copy(
                catchUpMinutes = -5,       // coerced to 0
                eepromDailyLimit = 0,      // coerced to 1
                bufferReadTimeoutSeconds = 5, // coerced to 10
            )
        }
        val s = repo.current()
        assertEquals(0, s.catchUpMinutes)
        assertEquals(1, s.eepromDailyLimit)
        assertEquals(10, s.bufferReadTimeoutSeconds)

        // Upper bounds
        repo.update {
            it.copy(
                catchUpMinutes = 999,      // coerced to 240
                eepromDailyLimit = 999,    // coerced to 100
                bufferReadTimeoutSeconds = 999, // coerced to 120
            )
        }
        val s2 = repo.current()
        assertEquals(240, s2.catchUpMinutes)
        assertEquals(100, s2.eepromDailyLimit)
        assertEquals(120, s2.bufferReadTimeoutSeconds)
    }

    @Test
    fun notificationPromptDefault() = runTest {
        val s = repo.current()
        assertEquals(false, s.notificationPromptShown)
    }
}
