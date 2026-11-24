package com.latiao.reader.util

import java.util.Calendar

/**
 * RSS 订阅自动刷新：纯判定逻辑（无 Android 依赖，便于 JVM 单测）。
 *
 * 三档模式：
 * - manual   ：仅手动，永不自动触发
 * - onopen   ：打开/回前台时，距上次成功刷新 >= hours 小时则补刷
 * - scheduled：每天到设定时间点自动刷；错过的时间点在下次打开时补刷
 *
 * lastAt 取「上次成功自动刷新」的时间戳；scheduled 模式下每次触发后把 lastAt
 * 写成「本次命中的那个时间点」，这样同一时间点当天不会重复刷、跨天又能再次刷。
 */
object RssAutoRefresh {
    const val MODE_MANUAL = "manual"
    const val MODE_ONOPEN = "onopen"
    const val MODE_SCHEDULED = "scheduled"

    /** 判定结果：due=是否该刷；markAt=成功后应写入的 lastAt（默认用 now） */
    data class Decision(val due: Boolean, val markAt: Long = 0L)

    /** 解析时间点 CSV（HH:mm，逗号/中文逗号/空格分隔），返回按分钟排序去重后的分钟数（0..1439） */
    fun parseTimes(csv: String?): List<Int> {
        if (csv.isNullOrBlank()) return emptyList()
        return csv.split(',', '，', ' ', ';', '；')
            .mapNotNull { raw ->
                val s = raw.trim()
                val parts = s.split(':')
                if (parts.size != 2) return@mapNotNull null
                val h = parts[0].trim().toIntOrNull() ?: return@mapNotNull null
                val m = parts[1].trim().toIntOrNull() ?: return@mapNotNull null
                if (h in 0..23 && m in 0..59) h * 60 + m else null
            }
            .distinct()
            .sorted()
            .take(8)
    }

    /** 把时间点列表格式化回 CSV，供 UI 展示 */
    fun formatTimes(minutes: List<Int>): String = minutes.joinToString(",") { hhmm(it) }

    private fun hhmm(minuteOfDay: Int): String =
        "%02d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)

    /** 计算「分钟数」在某一天对应的绝对时间戳（毫秒） */
    private fun stampOf(dayMillis: Long, minuteOfDay: Int): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = dayMillis
        cal.set(Calendar.HOUR_OF_DAY, minuteOfDay / 60)
        cal.set(Calendar.MINUTE, minuteOfDay % 60)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    /** 取某天 00:00 的时间戳 */
    private fun startOfDay(now: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    /**
     * 核心判定。
     * @param now 当前时间戳（毫秒）
     * @param lastAt 上次成功自动刷新时间戳；0 表示从未刷过
     */
    fun decide(mode: String, hours: Int, timesCsv: String?, lastAt: Long, now: Long): Decision {
        if (now <= 0) return Decision(false)
        return when (mode) {
            MODE_ONOPEN -> {
                val threshold = hours.coerceIn(1, 72) * 3600_000L
                if (now - lastAt >= threshold) Decision(true, now) else Decision(false)
            }
            MODE_SCHEDULED -> {
                val minutes = parseTimes(timesCsv)
                if (minutes.isEmpty()) return Decision(false)
                val today = startOfDay(now)
                val hourMs = 3600_000L
                // 按时间从新到旧找「已经过去、且晚于 lastAt」的最近一个时间点。
                // 覆盖今天全部时间点 + 昨天全部时间点：昨天那个点用于「跨天首次打开补刷」。
                val candidates = buildList {
                    minutes.forEach { add(stampOf(today, it)) }
                    minutes.forEach { add(stampOf(today - 24 * hourMs, it)) }
                }.filter { it <= now && it > lastAt }.sortedDescending()
                if (candidates.isEmpty()) Decision(false)
                else Decision(true, candidates.first())
            }
            else -> Decision(false)
        }
    }

    /** 供设置页展示「上次刷新于…」用的友好描述（纯逻辑，无格式化 locale 依赖） */
    fun describeLastAt(lastAt: Long, now: Long): String {
        if (lastAt <= 0) return "尚未自动刷新过"
        val diffH = (now - lastAt) / 3600_000L
        return when {
            diffH < 1 -> "几分钟前自动刷新过"
            diffH < 24 -> "${diffH} 小时前自动刷新过"
            else -> "${diffH / 24} 天前自动刷新过"
        }
    }
}
