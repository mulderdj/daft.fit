package fit.daft.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import fit.daft.sync.background.NotificationSink
import fit.daft.sync.background.Notifier
import fit.daft.sync.background.NotifyKind
import fit.daft.sync.background.NotifyPermission
import fit.daft.sync.background.SystemNotification

/**
 * Background-job notifications over Android's NotificationManager (port of NotifyPlugin.java).
 *
 * One channel per kind (`daft.circle`, `daft.workout`, `daft.challenge`, `daft.sync`), apart from
 * RideService's ongoing `ride` channel. A tap opens [MainActivity] with an in-app target only
 * ([EXTRA_OPEN]); nothing is joined or paired from a notification. Without POST_NOTIFICATIONS
 * (Android 13+) or with notifications blocked, [show] returns false and the job carries on.
 */
class AndroidNotificationSink(
    private val context: Context,
    private val channelName: (NotifyKind) -> Pair<String, String> = { it.id to "" },
) : NotificationSink {

    override fun permission(): NotifyPermission {
        val enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            return if (!granted) NotifyPermission.DENIED else if (enabled) NotifyPermission.GRANTED else NotifyPermission.DENIED
        }
        return if (enabled) NotifyPermission.GRANTED else NotifyPermission.DENIED
    }

    /** Creates (or renames, in the rider's language) every kind's channel; an existing one keeps the rider's choices. */
    fun ensureChannels() {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        for (kind in NotifyKind.entries) {
            val (name, description) = channelName(kind)
            val channel = NotificationChannel(channelId(kind), Notifier.clip(name, 40), NotificationManager.IMPORTANCE_DEFAULT)
            if (description.isNotBlank()) channel.description = Notifier.clip(description, 200)
            nm.createNotificationChannel(channel)
        }
    }

    override suspend fun show(notification: SystemNotification): Boolean {
        if (permission() != NotifyPermission.GRANTED) return false
        return try {
            ensureChannels()
            val id = notificationId(notification.kind, notification.tag)
            val intent = Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            Notifier.sanitizeOpen(notification.open)?.let { intent.putExtra(EXTRA_OPEN, it) }
            val tap = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val builder = NotificationCompat.Builder(context, channelId(notification.kind))
                .setSmallIcon(R.drawable.ic_stat_daft)
                .setContentTitle(notification.title)
                .setAutoCancel(true)
                .setContentIntent(tap)
            if (notification.body.isNotBlank()) {
                builder.setContentText(notification.body).setStyle(NotificationCompat.BigTextStyle().bigText(notification.body))
            }
            NotificationManagerCompat.from(context).notify(id, builder.build())
            true
        } catch (_: SecurityException) {
            false // permission taken back meanwhile
        }
    }

    companion object {
        const val ACTION_OPEN: String = "fit.daft.app.action.NOTIFY_OPEN"
        const val EXTRA_OPEN: String = "fit.daft.app.NOTIFY_OPEN"

        fun channelId(kind: NotifyKind): String = "daft.${kind.id}"

        /** The same kind and tag give the same id: a new notification replaces the one before. */
        fun notificationId(kind: NotifyKind, tag: String): Int = "daft:${kind.id}:${tag.take(Notifier.MAX_TAG)}".hashCode() and 0x7fffffff
    }
}
