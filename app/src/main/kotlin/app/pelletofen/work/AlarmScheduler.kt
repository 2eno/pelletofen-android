package app.pelletofen.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.pelletofen.core.schedule.Occurrence
import app.pelletofen.core.schedule.ScheduleCalculator
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.schedule.ScheduleRepository
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.util.DebugLog
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Clock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sets one exact alarm for the next schedule occurrence (setExactAndAllowWhileIdle, also in
 * Doze). Without the exact alarm permission it falls back to an inexact alarm, and the periodic
 * monitor work catches up.
 */
@Singleton
class AlarmScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val schedules: ScheduleRepository,
    private val settings: SettingsRepository,
    private val db: AppDatabase,
    private val clock: Clock,
    private val log: DebugLog,
) {
    private val alarmManager: AlarmManager get() = context.getSystemService(AlarmManager::class.java)

    fun canScheduleExactAlarms(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()

    /** The next occurrence over all stoves of the current session. */
    suspend fun nextOccurrence(): Pair<String, Occurrence>? {
        val s = settings.current()
        if (s.schedulesPaused) return null
        val devices = db.devices().all(s.demoMode).map { it.key }.toSet()
        val now = clock.instant()
        return schedules.deviceKeys().filter { it in devices }
            .mapNotNull { key -> ScheduleCalculator.next(schedules.load(key), now, clock.zone)?.let { key to it } }
            .minByOrNull { it.second.instant }
    }

    suspend fun reschedule() {
        val next = nextOccurrence()
        val intent = pendingIntent()
        if (next == null) {
            alarmManager.cancel(intent)
            log.i("no schedule alarm")
            return
        }
        val at = next.second.instant.toEpochMilli()
        if (canScheduleExactAlarms()) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
        log.i("schedule alarm at ${next.second.instant} (${next.second.key}), exact=${canScheduleExactAlarms()}")
    }

    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, ScheduleAlarmReceiver::class.java).setAction(ACTION_ALARM),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val ACTION_ALARM = "app.pelletofen.action.SCHEDULE_ALARM"
        private const val REQUEST_CODE = 1001
    }
}

/** The alarm only starts the work; the network call runs in WorkManager (with retries). */
@AndroidEntryPoint
class ScheduleAlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var work: WorkScheduler

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmScheduler.ACTION_ALARM) work.runSchedulesNow("alarm")
    }
}

/**
 * After reboot, app update, time or time zone change: catch up and set the alarm again.
 *
 * The receiver is exported for system broadcasts, but the manifest requires a signature
 * permission only the system (and this app) passes, so other apps cannot send these actions.
 * As a second guard, the catch-up run is throttled to once per [MIN_INTERVAL_MS].
 */
@AndroidEntryPoint
class SystemEventReceiver : BroadcastReceiver() {
    @Inject lateinit var work: WorkScheduler

    override fun onReceive(context: Context, intent: Intent) {
        handle(intent.action, { work.runSchedulesNow(it) }, { work.ensurePeriodic() }, System.currentTimeMillis())
    }

    companion object {
        const val MIN_INTERVAL_MS = 60_000L
        private val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
        private val lastRun = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE)

        internal fun resetThrottle() = lastRun.set(Long.MIN_VALUE)

        internal fun handle(action: String?, runNow: (String) -> Unit, ensurePeriodic: () -> Unit, nowMs: Long) {
            if (action !in ACTIONS) return
            val last = lastRun.get()
            if (last != Long.MIN_VALUE && nowMs - last in 0 until MIN_INTERVAL_MS) return
            lastRun.set(nowMs)
            runNow(action ?: "system")
            ensurePeriodic()
        }
    }
}
