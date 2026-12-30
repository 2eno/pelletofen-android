package app.pelletofen.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.pelletofen.MainActivity
import app.pelletofen.R
import app.pelletofen.data.settings.NotificationType
import app.pelletofen.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Notifications with one channel per type; each type can be switched off in the settings. */
@Singleton
class Notifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) {
    fun createChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channels = listOf(
            NotificationChannel(channelId(NotificationType.ALARM), context.getString(R.string.channel_alarm), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(channelId(NotificationType.IGNITION), context.getString(R.string.channel_ignition), NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(channelId(NotificationType.PELLETS), context.getString(R.string.channel_pellets), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(channelId(NotificationType.OFFLINE), context.getString(R.string.channel_offline), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(
                channelId(NotificationType.SCHEDULE_FAILED),
                context.getString(R.string.channel_schedule_failed),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
            NotificationChannel(SERVICE_CHANNEL, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_MIN),
        )
        manager.createNotificationChannels(channels)
    }

    /** False if the permission is missing (Android 13+) or notifications of the app are off in the system settings. */
    fun canPost(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            )

    private fun channelBlocked(type: NotificationType) =
        NotificationManagerCompat.from(context).getNotificationChannel(channelId(type))?.importance == NotificationManager.IMPORTANCE_NONE

    /** Posts a notification if the type is enabled and neither the app nor its channel is blocked. Returns true if posted. */
    suspend fun notify(type: NotificationType, title: String, text: String, tag: String, openSchedules: Boolean = false): Boolean {
        if (type !in settings.current().enabledNotifications || !canPost() || channelBlocked(type)) return false
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (openSchedules) action = MainActivity.ACTION_OPEN_SCHEDULES
        }
        val pending = PendingIntent.getActivity(context, type.ordinal, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, channelId(type))
            .setSmallIcon(R.drawable.ic_stat_flame)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(
                if (type == NotificationType.ALARM ||
                    type == NotificationType.IGNITION
                ) {
                    NotificationCompat.CATEGORY_ALARM
                } else {
                    NotificationCompat.CATEGORY_STATUS
                },
            )
            .setPriority(
                if (type == NotificationType.ALARM ||
                    type == NotificationType.IGNITION
                ) {
                    NotificationCompat.PRIORITY_HIGH
                } else {
                    NotificationCompat.PRIORITY_DEFAULT
                },
            )
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(tag, type.ordinal, notification)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    fun cancel(type: NotificationType, tag: String) = NotificationManagerCompat.from(context).cancel(tag, type.ordinal)

    /** Low-priority notification shown while a schedule action runs as foreground work (Android < 12). */
    fun serviceNotification(): Notification = NotificationCompat.Builder(context, SERVICE_CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_flame)
        .setContentTitle(context.getString(R.string.notify_schedule_running))
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setOngoing(true)
        .build()

    companion object {
        const val SERVICE_CHANNEL = "service"
        const val SERVICE_NOTIFICATION_ID = 4711

        fun channelId(type: NotificationType) = type.name.lowercase()

        /** Opens the notification settings of the app: the way to allow them where there is no permission to request. */
        fun openSystemSettings(activityContext: Context) = activityContext.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activityContext.packageName),
        )
    }
}
