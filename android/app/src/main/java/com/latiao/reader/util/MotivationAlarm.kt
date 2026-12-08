package com.latiao.reader.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * 劝学提醒闹钟：不精确周期闹钟（ELAPSED_REALTIME_WAKEUP），无需精确闹钟 / 自启敏感权限。
 *
 * 周期 6 小时；每次触发只做「判定」，真正的 12h / 白天 / 每天一条限制在 MotivationRules 里，
 * 所以闹钟被系统延迟、合并甚至国产 ROM 杀掉都不会误推、重复推。国产 ROM 不触发时，
 * 还有「打开 App / 回前台」的可靠补发兜底。
 */
object MotivationAlarm {
    private const val ACTION_TICK = "com.latiao.reader.MOTIVATION_TICK"
    private const val REQ = 87011
    private const val PERIOD_MS = 6L * 60 * 60 * 1000

    fun schedule(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = tickPending(context)
        runCatching {
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + PERIOD_MS,
                PERIOD_MS,
                pi
            )
        }
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(tickPending(context)) }
    }

    private fun tickPending(context: Context): PendingIntent {
        val intent = Intent(context, MotivationReceiver::class.java).setAction(ACTION_TICK)
        return PendingIntent.getBroadcast(
            context, REQ, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun isTickIntent(intent: Intent?): Boolean = intent?.action == ACTION_TICK
}
