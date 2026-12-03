package com.aydin.downloader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.util.concurrent.ConcurrentHashMap

object DownloadNotifications {
    private const val CHANNEL_ID = "aydin_download_progress"
    private val lastUpdate = ConcurrentHashMap<String, Long>()
    private val lastState = ConcurrentHashMap<String, String>()
    private val lastPercent = ConcurrentHashMap<String, Int>()

    fun update(context: Context, item: EngineDownload) {
        val now = System.currentTimeMillis()
        val percent = (item.progress * 100).toInt()
        val previousState = lastState[item.id]
        val previousPercent = lastPercent[item.id]
        if (previousState == item.state && previousPercent == percent &&
            now - (lastUpdate[item.id] ?: 0L) < 1000L) return
        lastUpdate[item.id] = now
        lastState[item.id] = item.state
        lastPercent[item.id] = percent

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "وضعیت دانلودها", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "نمایش پیشرفت دانلودهای AYDIN و کنترل آنها از اعلان"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context, 100, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseIntent = Intent(context, DownloadActionReceiver::class.java).apply {
            action = DownloadActionReceiver.ACTION_PAUSE
            putExtra(DownloadActionReceiver.EXTRA_DOWNLOAD_ID, item.id)
        }
        val resumeIntent = Intent(context, DownloadActionReceiver::class.java).apply {
            action = DownloadActionReceiver.ACTION_RESUME
            putExtra(DownloadActionReceiver.EXTRA_DOWNLOAD_ID, item.id)
        }
        val pausePending = PendingIntent.getBroadcast(
            context, item.id.hashCode() xor 0x51A, pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val resumePending = PendingIntent.getBroadcast(
            context, item.id.hashCode() xor 0x72B, resumeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val active = item.state == "running" || item.state == "queued" || item.state == "checking"
        val status = when (item.state) {
            "queued" -> "در صف دانلود"
            "checking" -> "در حال بررسی سرور"
            "running" -> "در حال دانلود • $percent٪"
            "paused" -> "دانلود متوقف شده • $percent٪"
            "completed" -> "دانلود تکمیل شد"
            "failed" -> "دانلود ناموفق: " + (item.error ?: "خطای نامشخص")
            "cancelled" -> "دانلود لغو شد"
            else -> "وضعیت دانلود"
        }
        val sizeText = formatSize(item.downloaded) +
            if (item.total > 0) " از " + formatSize(item.total) else " دریافت‌شده"

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(item.fileName)
            .setContentText(if (item.state == "completed" || item.state == "failed" || item.state == "cancelled") status else "$status • $sizeText")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$status\n$sizeText"))
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(active || item.state == "paused")
            .setAutoCancel(!active && item.state != "paused")
        if (item.total > 0) builder.setProgress(100, percent, false)
        else builder.setProgress(0, 0, true)
        builder.addAction(android.R.drawable.ic_media_pause, "توقف دانلود", pausePending)
        builder.addAction(android.R.drawable.ic_media_play, "شروع دانلود", resumePending)

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId(item.id), builder.build())
        }
    }

    private fun notificationId(id: String): Int = (id.hashCode() and 0x7fffffff).coerceAtLeast(1)

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var index = -1
        do {
            value /= 1024.0
            index++
        } while (value >= 1024.0 && index < units.lastIndex)
        return String.format(java.util.Locale.US, "%.1f %s", value, units[index])
    }
}

class DownloadActionReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_DOWNLOAD_ID) ?: return
        when (intent.action) {
            ACTION_PAUSE -> SegmentedDownloadEngine.pause(id)
            ACTION_RESUME -> SegmentedDownloadEngine.resume(id)
        }
    }

    companion object {
        const val EXTRA_DOWNLOAD_ID = "com.aydin.downloader.EXTRA_DOWNLOAD_ID"
        const val ACTION_PAUSE = "com.aydin.downloader.action.PAUSE_DOWNLOAD"
        const val ACTION_RESUME = "com.aydin.downloader.action.RESUME_DOWNLOAD"
    }
}
