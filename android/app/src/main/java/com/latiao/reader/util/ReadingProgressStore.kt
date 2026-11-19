package com.latiao.reader.util

import android.content.Context
import com.latiao.reader.model.Locator

/**
 * 阅读进度的「即时镜像」。
 *
 * 为什么需要它：进度主存储在 Room 的 books 表，但写库发生在协程的异步 IO 里 ——
 * 用户翻到某处立刻按返回、切后台，或进程被系统回收时，ViewModel 的协程会被取消，
 * 最后一次滚动还没落库，下次打开就退回旧位置。
 *
 * SharedPreferences 的 apply() 会同步更新进程内内存、由系统排队异步落盘，
 * 不依赖任何协程作用域；退出 / 切后台时再用 commit() 强制刷盘兜底。
 * 因此它是「协程被取消也还在」的第二份进度。
 *
 * 这是完全独立的轻量存储：不新增 Room 字段、不升数据库版本，
 * 绝不会触发 DbBackup.resetIfVersionMismatch 删库丢订阅 / 书架 / 译文。
 *
 * 每本书保存一个带时间戳的快照，恢复时与 Room 的 lastReadAt 比较，取较新的一份。
 */
data class ProgressSnapshot(
    val locator: Locator,
    val savedAt: Long
) {
    /** 全零快照等价于「从未读过」，不能用来覆盖 Room 里的真实进度 */
    fun isMeaningful(): Boolean =
        savedAt > 0L &&
            (locator.chapterIndex > 0 || locator.blockIndex > 0 ||
                locator.pageIndex > 0 || locator.ratio > 0f)
}

class ReadingProgressStore(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(bookId: Long): ProgressSnapshot? {
        val p = prefix(bookId)
        val ts = sp.getLong(p + KEY_TS, 0L)
        if (ts <= 0L || !sp.contains(p + KEY_CH)) return null
        return ProgressSnapshot(
            locator = Locator(
                chapterIndex = sp.getInt(p + KEY_CH, 0).coerceAtLeast(0),
                blockIndex = sp.getInt(p + KEY_BLOCK, 0).coerceAtLeast(0),
                pageIndex = sp.getInt(p + KEY_PAGE, 0).coerceAtLeast(0),
                ratio = sp.getFloat(p + KEY_RATIO, 0f).coerceIn(0f, 1f)
            ),
            savedAt = ts
        )
    }

    /** 每次滚动即时更新内存镜像。apply 不阻塞主线程，可直接在位置上报处调用。 */
    fun save(bookId: Long, locator: Locator, at: Long = System.currentTimeMillis()) {
        val p = prefix(bookId)
        sp.edit()
            .putInt(p + KEY_CH, locator.chapterIndex)
            .putInt(p + KEY_BLOCK, locator.blockIndex)
            .putInt(p + KEY_PAGE, locator.pageIndex)
            .putFloat(p + KEY_RATIO, locator.ratio)
            .putLong(p + KEY_TS, at)
            .apply()
    }

    /**
     * 退出 / 切后台时强制同步落盘。
     * commit 会把之前所有 apply 排队的改动一并写入磁盘，确保进程被回收前进度已持久化。
     * 只在离开阅读页时调用一次，文件只有几十 KB，主线程开销可忽略。
     */
    fun flush() {
        try {
            sp.edit().putLong(KEY_FLUSH, System.currentTimeMillis()).commit()
        } catch (_: Exception) {
            // 刷盘失败不该让退出流程崩溃，Room 主存储仍是第二道保险
        }
    }

    fun clear(bookId: Long) {
        val p = prefix(bookId)
        sp.edit()
            .remove(p + KEY_CH)
            .remove(p + KEY_BLOCK)
            .remove(p + KEY_PAGE)
            .remove(p + KEY_RATIO)
            .remove(p + KEY_TS)
            .apply()
    }

    private fun prefix(bookId: Long) = "b$bookId."

    private companion object {
        const val FILE = "reading_progress_v1"
        const val KEY_CH = "ch"
        const val KEY_BLOCK = "blk"
        const val KEY_PAGE = "page"
        const val KEY_RATIO = "ratio"
        const val KEY_TS = "ts"
        const val KEY_FLUSH = "_flush"
    }
}
