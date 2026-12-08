package com.latiao.reader.util

import java.util.Calendar

/**
 * 劝学激励：纯判定逻辑（无 Android 依赖，便于 JVM 单测）。
 * 与桌面端 js/motivation.js 判定口径保持一致：
 * - 距上次有效阅读 >= 12 小时
 * - 仅白天 8:00–22:00（深夜命中顺延到次日，交给下次触发）
 * - 每天最多一条
 * - 没有任何阅读记录时不推（新用户不打扰）
 * - 勋章 3 赛道 × 5 级，达到阈值解锁一次
 */
object MotivationRules {
    const val NUDGE_GAP_MS = 12L * 60 * 60 * 1000
    const val SESSION_MIN_MS = 60L * 1000
    const val DAY_START = 8
    const val DAY_END = 22

    data class Decision(val due: Boolean, val reason: String)
    data class Badge(
        val id: String, val track: String, val level: Int,
        val name: String, val threshold: Long, val desc: String
    )

    val BADGES: List<Badge> = listOf(
        Badge("t1", "time", 1, "初窥门径", 1L * 3600000, "累计读书 1 小时"),
        Badge("t2", "time", 2, "手不释卷", 10L * 3600000, "累计读书 10 小时"),
        Badge("t3", "time", 3, "韦编三绝", 50L * 3600000, "累计读书 50 小时"),
        Badge("t4", "time", 4, "焚膏继晷", 200L * 3600000, "累计读书 200 小时"),
        Badge("t5", "time", 5, "学富五车", 1000L * 3600000, "累计读书 1000 小时"),
        Badge("b1", "books", 1, "开卷有益", 1, "读完 1 本书"),
        Badge("b2", "books", 2, "略读群书", 5, "读完 5 本书"),
        Badge("b3", "books", 3, "含英咀华", 20, "读完 20 本书"),
        Badge("b4", "books", 4, "博览群书", 100, "读完 100 本书"),
        Badge("b5", "books", 5, "坐拥书城", 500, "读完 500 本书"),
        Badge("p1", "pages", 1, "积页成裘", 100, "读完 100 页"),
        Badge("p2", "pages", 2, "千页一瞬", 1000, "读完 1000 页"),
        Badge("p3", "pages", 3, "万卷可读", 10000, "读完 1 万页"),
        Badge("p4", "pages", 4, "纸背磨穿", 50000, "读完 5 万页"),
        Badge("p5", "pages", 5, "汗牛充栋", 200000, "读完 20 万页")
    )

    /** yyyy-MM-dd，与桌面端 dateKey 一致 */
    fun dateKey(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = if (ts > 0) ts else System.currentTimeMillis() }
        return String.format(
            "%04d-%02d-%02d",
            c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)
        )
    }

    /**
     * 是否该推送劝学通知。
     * @param lastEffectiveReadAt 最近一次有效阅读（读满1分钟）完成时刻，0 表示无记录
     * @param lastNudgeDate 上次推送日期（dateKey），空表示今天没推过
     */
    fun decide(
        enabled: Boolean,
        now: Long,
        lastEffectiveReadAt: Long,
        lastNudgeDate: String,
        nudgeHour: Int
    ): Decision {
        if (!enabled) return Decision(false, "disabled")
        if (lastEffectiveReadAt <= 0) return Decision(false, "no-record")
        if (now - lastEffectiveReadAt < NUDGE_GAP_MS) return Decision(false, "too-soon")
        if (nudgeHour < DAY_START || nudgeHour >= DAY_END) return Decision(false, "night")
        if (lastNudgeDate == dateKey(now)) return Decision(false, "today-sent")
        return Decision(true, "ok")
    }

    fun hourOf(ts: Long): Int =
        Calendar.getInstance().apply { timeInMillis = ts }.get(Calendar.HOUR_OF_DAY)

    /** 返回本次新解锁勋章 id（会过滤已解锁的） */
    fun newlyUnlocked(
        seen: Set<String>, totalReadMs: Long, finishedBooks: Long, finishedPages: Long
    ): List<Badge> = BADGES.filter { b ->
        val value = when (b.track) {
            "time" -> totalReadMs
            "books" -> finishedBooks
            else -> finishedPages
        }
        value >= b.threshold && b.id !in seen
    }
}
