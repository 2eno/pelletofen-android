package app.pelletofen.notify

import android.content.Context
import app.pelletofen.R
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.backend.StoveException
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.db.AlertStateEntity
import app.pelletofen.data.db.AppDatabase
import app.pelletofen.data.repo.ReadingListener
import app.pelletofen.data.settings.NotificationType
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Kind of alarm derived from the English alarm text of the register map. */
enum class AlarmKind { IGNITION, PELLETS, OTHER }

object AlarmClassifier {
    fun kind(englishText: String?): AlarmKind {
        val t = englishText?.uppercase() ?: return AlarmKind.OTHER
        return when {
            "IGNITION" in t || "NO SWITCH ON" in t || "NO FIRE" in t || "ACCENSIONE" in t -> AlarmKind.IGNITION
            "PELLET" in t && ("FINISH" in t || "DEPLET" in t || "EMPTY" in t || "END" in t || "ESAURIT" in t) -> AlarmKind.PELLETS
            else -> AlarmKind.OTHER
        }
    }
}

/**
 * Turns readings into notifications: alarm (with clear text), ignition failed, pellets low/empty,
 * stove offline or not monitored (login rejected, cloud error).
 * Each condition is notified once until it is gone; a refused notification is retried on the next reading.
 * The offline and pellets low notifications are removed once the condition is gone; alarm notifications stay.
 */
@Singleton
class AlertMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val notifier: Notifier,
) : ReadingListener {
    private val mutex = Mutex()

    override suspend fun onReading(device: StoveDevice, view: StoveView) = mutex.withLock {
        val old = db.cache().alertState(device.key) ?: AlertStateEntity(device.key)
        var state = old.copy(consecutiveFailures = 0)
        if (old.offline) {
            state = state.copy(offline = false)
            notifier.cancel(NotificationType.OFFLINE, device.key)
        }
        val alarmKey = if (view.alarmActive) (view.alarmCode?.toPlainString() ?: "") + "|" + (view.alarmTextEnglish ?: view.statusTextEnglish) else null
        var alarmReported = alarmKey == old.alarmCode
        if (alarmKey != null && !alarmReported) {
            val text = view.alarmText ?: view.statusText ?: "?"
            alarmReported = when (AlarmClassifier.kind(view.alarmTextEnglish ?: view.statusTextEnglish)) {
                AlarmKind.IGNITION -> notifier.notify(
                    NotificationType.IGNITION,
                    context.getString(R.string.notify_ignition_title, device.name),
                    context.getString(R.string.notify_alarm_text, text),
                    device.key,
                )
                AlarmKind.PELLETS -> notifier.notify(
                    NotificationType.PELLETS,
                    context.getString(R.string.notify_pellets_empty_title, device.name),
                    context.getString(R.string.notify_alarm_text, text),
                    device.key,
                )
                AlarmKind.OTHER -> notifier.notify(
                    NotificationType.ALARM,
                    context.getString(R.string.notify_alarm_title, device.name),
                    context.getString(R.string.notify_alarm_text, text),
                    device.key,
                )
            }
        }
        state = state.copy(alarmCode = alarmKey.takeIf { alarmReported })
        val low = view.pelletReserveLow // null = unknown: keep the notification and the flag
        var lowReported = old.pelletLow
        if (low == false && lowReported) {
            lowReported = false
            notifier.cancel(NotificationType.PELLETS, device.key + "/reserve")
        }
        if (low == true && !lowReported) {
            lowReported = notifier.notify(
                NotificationType.PELLETS,
                context.getString(R.string.notify_pellets_low_title, device.name),
                context.getString(R.string.notify_pellets_low_text),
                device.key + "/reserve",
            )
        }
        state = state.copy(pelletLow = lowReported)
        db.cache().saveAlertState(state)
    }

    override suspend fun onReadFailed(device: StoveDevice, error: Throwable) = mutex.withLock {
        if (error !is StoveException) return@withLock
        val (title, text) = when (error) {
            is StoveException.StoveNotResponding -> R.string.notify_offline_title to R.string.notify_offline_text
            is StoveException.Network -> R.string.notify_offline_title to R.string.notify_offline_cloud_text
            is StoveException.InvalidCredentials, is StoveException.NotLoggedIn ->
                R.string.notify_not_monitored_title to R.string.notify_offline_login_text
            is StoveException.Http, is StoveException.Protocol ->
                R.string.notify_not_monitored_title to R.string.notify_offline_error_text
            is StoveException.WriteNotConfirmed -> return@withLock // not a read error
        }
        val old = db.cache().alertState(device.key) ?: AlertStateEntity(device.key)
        val failures = old.consecutiveFailures + 1
        var offline = old.offline
        if (!offline && failures >= OFFLINE_AFTER_FAILURES) {
            offline = notifier.notify(
                NotificationType.OFFLINE,
                context.getString(title, device.name),
                context.getString(text),
                device.key,
            )
        }
        db.cache().saveAlertState(old.copy(consecutiveFailures = failures, offline = offline))
    }

    companion object {
        const val OFFLINE_AFTER_FAILURES = 2
    }
}
