package com.latiao.reader.util

import android.content.Context

/**
 * 劝学激励数据：完全独立的 SharedPreferences 文件，不新增 Room 字段、不升任何数据库版本，
 * 绝不会触发 DbBackup.resetIfVersionMismatch 删库。
 *
 * 会话计时规则：阅读页前台累计满 60 秒才算一次有效阅读，写入 lastEffectiveReadAt 并累加
 * totalReadMs；切后台 / 离开阅读页时结算。RSS 阅读不接入本存储。
 */
class MotivationStore(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    data class Stats(
        val totalReadMs: Long = 0L,
        val finishedBooks: Long = 0L,
        val finishedPages: Long = 0L,
        val lastEffectiveReadAt: Long = 0L,
        val lastNudgeAt: Long = 0L,
        val lastNudgeDate: String = "",
        val nudgesSent: Long = 0L,
        val seenBadges: Set<String> = emptySet()
    )

    fun stats(): Stats = Stats(
        totalReadMs = sp.getLong(K_TOTAL_MS, 0L),
        finishedBooks = sp.getLong(K_BOOKS, 0L),
        finishedPages = sp.getLong(K_PAGES, 0L),
        lastEffectiveReadAt = sp.getLong(K_LAST_READ, 0L),
        lastNudgeAt = sp.getLong(K_LAST_NUDGE, 0L),
        lastNudgeDate = sp.getString(K_NUDGE_DATE, "") ?: "",
        nudgesSent = sp.getLong(K_NUDGES, 0L),
        seenBadges = sp.getStringSet(K_SEEN, emptySet())?.toSet() ?: emptySet()
    )

    fun commitSession(ms: Long, at: Long = System.currentTimeMillis()): Boolean {
        if (ms < MotivationRules.SESSION_MIN_MS) return false
        sp.edit()
            .putLong(K_TOTAL_MS, sp.getLong(K_TOTAL_MS, 0L) + ms)
            .putLong(K_LAST_READ, at)
            .commit()
        return true
    }

    /** 读完一本：幂等由调用方保证（只在 ratio 跨阈值时调一次） */
    fun addFinishedBook(pages: Int) {
        sp.edit()
            .putLong(K_BOOKS, sp.getLong(K_BOOKS, 0L) + 1)
            .putLong(K_PAGES, sp.getLong(K_PAGES, 0L) + pages.coerceAtLeast(0))
            .commit()
    }

    fun markNudged(at: Long) {
        sp.edit()
            .putLong(K_LAST_NUDGE, at)
            .putString(K_NUDGE_DATE, MotivationRules.dateKey(at))
            .putLong(K_NUDGES, sp.getLong(K_NUDGES, 0L) + 1)
            .apply()
    }

    fun addSeenBadges(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val cur = sp.getStringSet(K_SEEN, emptySet())?.toMutableSet() ?: mutableSetOf()
        cur.addAll(ids)
        sp.edit().putStringSet(K_SEEN, cur).apply()
    }

    companion object {
        const val FILE = "motivation_v1"
        private const val K_TOTAL_MS = "total_read_ms"
        private const val K_BOOKS = "finished_books"
        private const val K_PAGES = "finished_pages"
        private const val K_LAST_READ = "last_effective_read_at"
        private const val K_LAST_NUDGE = "last_nudge_at"
        private const val K_NUDGE_DATE = "nudge_date"
        private const val K_NUDGES = "nudges_sent"
        private const val K_SEEN = "seen_badges"
    }
}
