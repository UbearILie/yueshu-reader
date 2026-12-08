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

    /** 劝学 / 勋章通知 channel（有声音，区别于下载用的静音 channel） */
    private const val MOTIVATION_CHANNEL_ID = "reader_motivation"
    private const val MOTIVATION_CHANNEL_NAME = "读书提醒"
    const val ID_MOTIVATION = 87001
    const val ID_BADGE = 87002

    /** 通知里的打开入口：MainActivity 读这个 extra 直接进阅读页 */
    const val EXTRA_OPEN_BOOK_ID = "openBookId"
    /** 通知类型：nudge=劝学 / badge=勋章，MainActivity 据此决定落地页 */
    const val EXTRA_NOTIFICATION_TYPE = "notificationType"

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

    private fun ensureMotivationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm?.getNotificationChannel(MOTIVATION_CHANNEL_ID) == null) {
                nm?.createNotificationChannel(
                    NotificationChannel(
                        MOTIVATION_CHANNEL_ID, MOTIVATION_CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply { description = "读书提醒与勋章解锁（每天最多一条）" }
                )
            }
        }
    }

    /**
     * 劝学 / 勋章通知：点击回书架（type=budge 时由 MainActivity 打开勋章页）。
     * 未授权通知时静默跳过，不影响阅读。
     */
    fun motivation(context: Context, title: String, body: String, type: String) {
        if (!enabled(context)) return
        runCatching {
            ensureMotivationChannel(context)
            val intent = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_NOTIFICATION_TYPE, type)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = PendingIntent.getActivity(
                context, type.hashCode(), intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = NotificationCompat.Builder(context, MOTIVATION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(title)
                .setContentText(body.replace('\n', ' '))
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setOngoing(false)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            val id = if (type == "badge") ID_BADGE else ID_MOTIVATION
            NotificationManagerCompat.from(context).notify(id, n)
        }
    }
}
