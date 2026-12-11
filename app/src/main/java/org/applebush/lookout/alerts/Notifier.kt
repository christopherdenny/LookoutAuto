package org.applebush.lookout.alerts

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.applebush.lookout.MainActivity
import org.applebush.lookout.R
import org.applebush.lookout.data.ReviewItem
import org.applebush.lookout.data.prettyName
import org.applebush.lookout.ui.epochToTime

object Notifier {
    const val CH_ALERTS = "alerts"
    const val CH_DETECTIONS = "detections"
    const val CH_MONITOR = "monitor"
    const val MONITOR_ID = 1
    const val EXTRA_REVIEW_ID = "review_id"
    const val EXTRA_CAMERA = "camera"
    const val EXTRA_START = "start"
    private const val GROUP = "reviews"

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CH_ALERTS, "Alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Frigate alerts (by default, people and cars)"
                },
                NotificationChannel(CH_DETECTIONS, "Detections", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Lower-priority Frigate detections"
                },
                NotificationChannel(CH_MONITOR, "Background connection", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Required by Android while Lookout stays connected. You can turn this channel off."
                    setShowBadge(false)
                },
            )
        )
    }

    fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    fun idFor(r: ReviewItem) = r.id.hashCode()

    /** True while the user hasn't dismissed or tapped this review's notification. */
    fun isShowing(ctx: Context, r: ReviewItem): Boolean = runCatching {
        ctx.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == idFor(r) }
    }.getOrDefault(false)

    fun monitor(ctx: Context, text: String): Notification =
        NotificationCompat.Builder(ctx, CH_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_eye)
            .setContentTitle("Lookout is watching")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(openApp(ctx, null, 0))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    @SuppressLint("MissingPermission")
    fun updateMonitor(ctx: Context, text: String) {
        if (canPost(ctx)) NotificationManagerCompat.from(ctx).notify(MONITOR_ID, monitor(ctx, text))
    }

    /**
     * Posts (or silently updates) a review's notification. Calling again with the same review and an
     * AI [description] replaces the text without buzzing again.
     */
    @SuppressLint("MissingPermission")
    fun review(ctx: Context, r: ReviewItem, picture: Bitmap?, description: String? = null) {
        if (!canPost(ctx)) return
        val isAlert = r.severity == "alert"
        val id = idFor(r)
        val title = "${r.title} · ${r.camera.prettyName()}"
        val zones = r.data.zones.takeIf { it.isNotEmpty() }?.joinToString { it.prettyName() }
        val basic = buildString {
            append(if (isAlert) "Alert" else "Detection")
            append(" at ").append(epochToTime(r.startTime))
            zones?.let { append(" · ").append(it) }
        }
        val text = description ?: basic
        val b = NotificationCompat.Builder(ctx, if (isAlert) CH_ALERTS else CH_DETECTIONS)
            .setSmallIcon(R.drawable.ic_stat_eye)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(if (description != null) basic else null)
            .setWhen((r.startTime * 1000).toLong())
            .setShowWhen(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setPriority(if (isAlert) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setGroup(GROUP)
            .setContentIntent(openApp(ctx, r.id, id, r.camera, r.startTime))
            .addAction(0, "Snooze ${r.camera.prettyName()} 30 min", snooze(ctx, r.camera, 30, id))
            .addAction(0, "Snooze all 1 h", snooze(ctx, null, 60, id))
        if (picture != null) {
            b.setLargeIcon(picture).setStyle(
                NotificationCompat.BigPictureStyle()
                    .bigPicture(picture)
                    .bigLargeIcon(null as Bitmap?)
                    .setSummaryText(text)
            )
        } else {
            b.setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }
        NotificationManagerCompat.from(ctx).notify(id, b.build())
    }

    @SuppressLint("MissingPermission")
    fun summary(ctx: Context, count: Int, cameras: List<String>) {
        if (!canPost(ctx)) return
        val n = NotificationCompat.Builder(ctx, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_eye)
            .setContentTitle("$count alerts while Lookout was disconnected")
            .setContentText(cameras.distinct().joinToString { it.prettyName() })
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx, null, 2))
            .build()
        NotificationManagerCompat.from(ctx).notify(2, n)
    }

    @SuppressLint("MissingPermission")
    fun test(ctx: Context) {
        if (!canPost(ctx)) return
        val n = NotificationCompat.Builder(ctx, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_eye)
            .setContentTitle("Test alert")
            .setContentText("If you can see this, Lookout notifications work.")
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        NotificationManagerCompat.from(ctx).notify(3, n)
    }

    private fun snooze(ctx: Context, camera: String?, minutes: Int, notificationId: Int): PendingIntent {
        val i = Intent(ctx, SnoozeReceiver::class.java).apply {
            camera?.let { putExtra(SnoozeReceiver.EXTRA_CAMERA, it) }
            putExtra(SnoozeReceiver.EXTRA_MINUTES, minutes)
            putExtra(SnoozeReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        }
        val requestCode = 31 * notificationId + minutes + (camera?.hashCode() ?: 0)
        return PendingIntent.getBroadcast(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun openApp(
        ctx: Context, reviewId: String?, requestCode: Int, camera: String? = null, start: Double = 0.0,
    ): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            reviewId?.let { putExtra(EXTRA_REVIEW_ID, it) }
            camera?.let { putExtra(EXTRA_CAMERA, it) }
            putExtra(EXTRA_START, start)
        }
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
