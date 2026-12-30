package app.pelletofen

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.pelletofen.cloud.AguaCloudClient
import app.pelletofen.cloud.CloudHttp
import app.pelletofen.core.demo.DemoBackend
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.history.HistoryRecorder
import app.pelletofen.data.repo.BackendProvider
import app.pelletofen.data.repo.CloudClientFactory
import app.pelletofen.data.repo.ReadingListener
import app.pelletofen.data.repo.RepositoryTiming
import app.pelletofen.data.repo.SessionManager
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.schedule.ScheduleRepository
import app.pelletofen.data.schedule.ScheduleRunner
import app.pelletofen.data.secure.InMemorySecretStore
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.notify.AlertMonitor
import app.pelletofen.notify.Notifier
import app.pelletofen.util.DebugLog
import app.pelletofen.widget.SummaryLoader
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

/** Hand-wired object graph for Robolectric tests (no Hilt, no Keystore). */
class TestGraph(
    cloudUrl: String? = null,
    val clock: Clock = Clock.systemDefaultZone(),
    listeners: Set<ReadingListener> = emptySet(),
    timing: RepositoryTiming = FAST,
    httpBuilder: OkHttpClient.Builder = OkHttpClient.Builder(),
    demoLatencyMillis: Long = 0,
    /** Written to the settings file before it is first read, to simulate a damaged file. */
    settingsBytes: ByteArray? = null,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val context: Context = ApplicationProvider.getApplicationContext()
    val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val dir: File = Files.createTempDirectory("pelletofen").toFile()
    private val settingsFile = File(dir, "settings.preferences_pb").also { file -> settingsBytes?.let(file::writeBytes) }
    val settings = SettingsRepository.forTesting(
        PreferenceDataStoreFactory.create(corruptionHandler = SettingsRepository.corruptionHandler, scope = scope) { settingsFile },
    )
    val secrets = InMemorySecretStore()
    val log = DebugLog({ db }, { settings }, clock, scope)
    val demo = DemoBackend(clock, latencyMillis = demoLatencyMillis)
    val factory = CloudClientFactory { config, provider ->
        AguaCloudClient(
            api = AguaCloudClient.api(cloudUrl ?: config.baseUrl, CloudHttp.client(provider, httpBuilder)),
            config = provider,
            sessions = secrets,
            credentials = secrets,
            nowMillis = clock::millis,
            sleep = { delay(5) },
        )
    }
    val backends = BackendProvider(settings, secrets, demo, factory)
    val notifier = Notifier(context, settings)
    val alertMonitor = AlertMonitor(context, db, notifier)
    val history = HistoryRecorder(db, clock)
    val repository = StoveRepository(backends, settings, db, clock, scope, listeners + alertMonitor + history, log, timing)
    val summary = SummaryLoader(db, settings)
    val schedules = ScheduleRepository(db)
    val runner = ScheduleRunner(schedules, repository, settings, db, notifier, clock, log, context)
    val session = SessionManager(settings, repository, backends, secrets, log, runner)

    /** Waits for running work, so that none of it meets the closed database and fails a later test. */
    fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        dir.deleteRecursively()
    }

    companion object {
        val FAST = RepositoryTiming(
            precheckMaxAge = Duration.ofSeconds(60),
            firstConfirmDelay = Duration.ofMillis(20),
            uiConfirmInterval = Duration.ofMillis(20),
            uiConfirmAttempts = 5,
            scheduleConfirmInterval = Duration.ofMillis(20),
            scheduleConfirmAttempts = 5,
        )
    }
}

/** A clock the test can move. */
class MutableClock(@Volatile var now: java.time.Instant, private val zone: java.time.ZoneId = java.time.ZoneId.of("Europe/Berlin")) : Clock() {
    override fun getZone(): java.time.ZoneId = zone

    override fun withZone(zone: java.time.ZoneId): Clock = MutableClock(now, zone)

    override fun instant(): java.time.Instant = now

    fun advance(d: Duration) {
        now = now.plus(d)
    }
}
