package io.github.bilidl.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.util.concurrent.ConcurrentHashMap

object DownloadNotifier {
    private const val CHANNEL_ID = "bilidl_download_progress"
    private const val CHANNEL_NAME = "BiliDL 下载进度"
    private const val THROTTLE_MS = 380L
    private val lastNotifyAt = ConcurrentHashMap<Int, Long>()

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun notifyProgress(
        context: Context,
        notificationId: Int,
        title: String,
        detail: String,
        percent: Int,
        indeterminate: Boolean = false,
        force: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        val prev = lastNotifyAt[notificationId] ?: 0L
        if (!force && now - prev < THROTTLE_MS) return
        lastNotifyAt[notificationId] = now

        runCatching {
            ensureChannel(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val builder = createBuilder(context)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(detail)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, percent.coerceIn(0, 100), indeterminate)
            nm.notify(notificationId, builder.build())
        }
    }

    fun notifyCompleted(
        context: Context,
        notificationId: Int,
        title: String,
        savedPath: String,
        contentUri: String,
        mimeType: String = "video/mp4",
    ) {
        lastNotifyAt.remove(notificationId)
        runCatching {
            ensureChannel(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val builder = createBuilder(context)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("下载完成 · $title")
                .setContentText(savedPath)
                .setOngoing(false)
                .setAutoCancel(true)
                .setProgress(0, 0, false)

            if (contentUri.isNotBlank()) {
                val playIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(contentUri), mimeType.ifBlank { "video/mp4" })
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                builder.setContentIntent(PendingIntent.getActivity(context, notificationId, playIntent, flags))
            }
            nm.notify(notificationId, builder.build())
        }
    }

    fun notifyFailed(
        context: Context,
        notificationId: Int,
        title: String,
        reason: String,
    ) {
        lastNotifyAt.remove(notificationId)
        runCatching {
            ensureChannel(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val builder = createBuilder(context)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("下载失败 · $title")
                .setContentText(reason)
                .setOngoing(false)
                .setAutoCancel(true)
                .setProgress(0, 0, false)
            nm.notify(notificationId, builder.build())
        }
    }

    @Suppress("DEPRECATION")
    private fun createBuilder(context: Context): Notification.Builder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            Notification.Builder(context)
        }
    }
}
