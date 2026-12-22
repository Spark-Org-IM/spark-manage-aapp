package org.sparkorg.sparkmanage.data.push

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.sparkorg.sparkmanage.MainActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.WorkStatusStore

/**
 * Local notification for a received push message.
 *
 * One channel ("Spark 推送") carries every level; the message level only
 * raises the notification priority. Android 13+ needs the runtime
 * POST_NOTIFICATIONS permission, which the settings screen requests when the
 * user turns push on.
 */
internal object PushNotifications {

    const val CHANNEL_ID = "spark_push"

    /** Creates the channel if needed; a no-op below Android 8. */
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.push_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.push_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    /** True when notifications may be posted right now. */
    fun canPost(context: Context): Boolean {
        // The system-wide Do Not Disturb switch wins over the app's own mode.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager?.currentInterruptionFilter ==
                NotificationManager.INTERRUPTION_FILTER_NONE
            ) {
                return false
            }
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    /** Shows [payload]; the caller has already de-duplicated it. */
    @SuppressLint("MissingPermission")
    fun show(context: Context, payload: PushPayload) {
        if (!WorkStatusStore.allowsNotification(context, payload.event)) return
        if (!canPost(context)) return
        ensureChannel(context)

        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(payload.title)
            .setContentText(payload.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(payload.body))
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(
                when (payload.level) {
                    "danger", "warn" -> NotificationCompat.PRIORITY_HIGH
                    else -> NotificationCompat.PRIORITY_DEFAULT
                }
            )

        if (payload.link.isNotBlank()) {
            val openLink = PendingIntent.getActivity(
                context,
                payload.link.hashCode(),
                Intent(Intent.ACTION_VIEW, Uri.parse(payload.link)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, context.getString(R.string.push_action_open), openLink)
        }

        // A stable id keeps an updated notice from stacking endlessly.
        NotificationManagerCompat.from(context)
            .notify(payload.id.hashCode(), builder.build())
    }
}
