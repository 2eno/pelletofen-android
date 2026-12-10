package app.pelletofen.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.repo.StoveRepository
import app.pelletofen.data.schedule.ScheduleRepository
import app.pelletofen.data.schedule.ScheduleRunner
import app.pelletofen.data.settings.SettingsRepository
import app.pelletofen.di.ApplicationScope
import app.pelletofen.notify.Notifier
import app.pelletofen.util.DebugLog
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Singleton
class WorkScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val schedules: ScheduleRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Runs due schedule entries as soon as there is network (expedited, retried with backoff). */
    fun runSchedulesNow(@Suppress("UNUSED_PARAMETER") reason: String) {
        val request = OneTimeWorkRequestBuilder<ScheduleWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofSeconds(30))
            .build()
        workManager.enqueueUniqueWork(SCHEDULE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /**
     * Periodic background work: monitoring (notifications, history) and a safety net for the
     * schedules if an alarm was lost. Android allows at most every 15 minutes.
     */
    fun ensurePeriodic() {
        scope.launch {
            val s = settings.current()
            if (!s.backgroundMonitoring && schedules.deviceKeys().isEmpty()) {
                workManager.cancelUniqueWork(MONITOR_WORK)
                return@launch
            }
            val minutes = maxOf(MIN_PERIODIC_MINUTES, s.pollIntervalMinutes.toLong())
            val request = PeriodicWorkRequestBuilder<MonitorWorker>(Duration.ofMinutes(minutes))
                .setConstraints(network)
                .build()
            workManager.enqueueUniquePeriodicWork(MONITOR_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }

    companion object {
        const val SCHEDULE_WORK = "schedule-run"
        const val MONITOR_WORK = "monitor"
        const val MIN_PERIODIC_MINUTES = 15L
    }
}

@HiltWorker
class ScheduleWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val runner: ScheduleRunner,
    private val alarms: AlarmScheduler,
    private val notifier: Notifier,
    private val log: DebugLog,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val report = try {
            runner.run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.e("schedule run failed", e)
            alarms.reschedule()
            return if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
        alarms.reschedule()
        return if (report.retryPending && runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ForegroundInfo(Notifier.SERVICE_NOTIFICATION_ID, notifier.serviceNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } else {
        ForegroundInfo(Notifier.SERVICE_NOTIFICATION_ID, notifier.serviceNotification())
    }

    companion object {
        const val MAX_RETRIES = 3
    }
}

@HiltWorker
class MonitorWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val stoves: StoveRepository,
    private val settings: SettingsRepository,
    private val db: AppDatabase,
    private val runner: ScheduleRunner,
    private val alarms: AlarmScheduler,
    private val log: DebugLog,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val s = settings.current()
        if (s.backgroundMonitoring) {
            db.devices().all(s.demoMode).forEach { device ->
                // errors are reported by the reading listeners (offline notification)
                runIgnoringFailures("refresh failed", log::e) { stoves.refresh(device.key) }
            }
        }
        runIgnoringFailures("schedule run failed", log::e) { runner.run() }
        alarms.reschedule()
        return Result.success()
    }
}

/**
 * Runs [block] and logs and ignores ordinary failures. A [CancellationException] is rethrown so that
 * a cancelled worker stops instead of continuing and reporting success.
 */
internal suspend fun runIgnoringFailures(message: String, onError: (String, Throwable) -> Unit, block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onError(message, e)
    }
}
