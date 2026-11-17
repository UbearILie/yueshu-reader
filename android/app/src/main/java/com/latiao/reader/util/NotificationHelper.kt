package com.latiao.reader.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.latiao.reader.MainActivity

/**
 * 书库下载的通知栏进度。
 * Android 13+ 需要先拿到 POST_NOTIFICATIONS 权限，没授权时全部静默跳过，不影响下载。
 */
object NotificationHelper {

    private const val CHANNEL_ID = "reader_download"
    private const val CHANNEL_NAME = "书库下载"

    /** 通知里的打开入口：MainActivity 读这个 extra 直接进阅读页 */
    const val EXTRA_OPEN_BOOK_ID = "openBookId"

    fun idFor(key: String): Int = ((key.hashCode() and 0x7fffffff) % 90000) + 1000

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                nm?.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW).apply {
                        setSound(null, null)
                        enableVibration(false)
                    }
                )
            }
        }
    }

    fun enabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }
            .getOrDefault(false)
    }

    fun progress(context: Context, id: Int, title: String, percent: Int) {
        if (!enabled(context)) return
        runCatching {
            ensureChannel(context)
            val indeterminate = percent < 0
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("正在下载")
                .setContentText(title)
                .setProgress(100, percent.coerceIn(0, 100), indeterminate)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            NotificationManagerCompat.from(context).notify(id, n)
        }
    }

    fun done(context: Context, id: Int, title: String, bookId: Long) {
        if (!enabled(context)) return
        runCatching {
            ensureChannel(context)
            val intent = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_BOOK_ID, bookId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = PendingIntent.getActivity(
                context, id, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("已加入书架")
                .setContentText(title)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setOngoing(false)
                .setProgress(0, 0, false)
                .build()
            NotificationManagerCompat.from(context).notify(id, n)
        }
    }

    fun failed(context: Context, id: Int, title: String, reason: String?) {
        if (!enabled(context)) return
        runCatching {
            ensureChannel(context)
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("下载失败")
                .setContentText("$title · ${reason ?: "未知错误"}")
                .setAutoCancel(true)
                .setOngoing(false)
                .build()
            NotificationManagerCompat.from(context).notify(id, n)
        }
    }

    fun cancel(context: Context, id: Int) {
        runCatching { NotificationManagerCompat.from(context).cancel(id) }
    }
}
