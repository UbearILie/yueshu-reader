package com.latiao.reader.util

import android.content.Context
import com.latiao.reader.ReaderApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 劝学协调器：把判定（MotivationRules）、存储（MotivationStore）、通知（NotificationHelper）串起来。
 *
 * 触发点：
 * - Application.onCreate 初始化并注册不精确闹钟（尽量实时推）；
 * - 进入书架 / 回前台时调用 maybeNudge()（可靠补发，覆盖国产 ROM 杀后台）；
 * - 阅读页结算会话、读完一本书时更新统计并检查勋章。
 *
 * enabled 开关从 DataStore 收集到内存缓存，避免同步调用点阻塞主线程。
 * 纯判定在 MotivationRules，无 Android 依赖，可 JVM 单测；本类只做 Android 侧编排。
 */
object MotivationManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var store: MotivationStore
    private lateinit var app: ReaderApplication
    @Volatile private var enabled: Boolean = true
    @Volatile private var initialized: Boolean = false

    /** 在 Application.onCreate 里调用一次 */
    fun init(application: ReaderApplication) {
        if (initialized) return
        app = application
        store = MotivationStore(application)
        initialized = true
        scope.launch {
            app.settings.prefs.collect { enabled = it.motivationEnabled }
        }
        runCatching { MotivationAlarm.schedule(application) }
    }

    /**
     * 判定并可能推送一条劝学通知。打开 App / 回前台 / 闹钟触发时调用。
     * 不阻塞调用方：IO 里判定、发通知。
     */
    suspend fun maybeNudge() = withContext(Dispatchers.IO) {
        runCatching {
            if (!initialized || !enabled || !NotificationHelper.enabled(app)) return@withContext
            val s = store.stats()
            val now = System.currentTimeMillis()
            val d = MotivationRules.decide(
                enabled = true,
                now = now,
                lastEffectiveReadAt = s.lastEffectiveReadAt,
                lastNudgeDate = s.lastNudgeDate,
                nudgeHour = MotivationRules.hourOf(now)
            )
            if (!d.due) return@withContext
            val poem = Poems.ALL[(s.nudgesSent % Poems.ALL.size).toInt()]
            val body = "${poem.poem}\n—— ${poem.author}\n${poem.nudge}"
            NotificationHelper.motivation(app, "阅书 · 该读书啦", body, "nudge")
            store.markNudged(now)
        }
    }

    /** 会话结算（满 60 秒才计入），并顺带检查勋章 */
    fun commitSession(ms: Long) {
        if (!initialized) return
        store.commitSession(ms)
        checkBadgesAndNotify()
    }

    /** 读完一本：记一本 + 页数，并检查勋章 */
    fun onBookFinished(pages: Int) {
        if (!initialized) return
        store.addFinishedBook(pages)
        checkBadgesAndNotify()
    }

    private fun checkBadgesAndNotify() {
        val s = store.stats()
        val got = MotivationRules.newlyUnlocked(s.seenBadges, s.totalReadMs, s.finishedBooks, s.finishedPages)
        if (got.isEmpty()) return
        store.addSeenBadges(got.map { it.id })
        if (!enabled) return
        got.forEach { b ->
            NotificationHelper.motivation(app, "阅书 · 解锁新勋章", "${b.name}（${b.desc}）", "badge")
        }
    }

    fun stats(): MotivationStore.Stats =
        if (initialized) store.stats() else MotivationStore.Stats()

    fun badges(): List<MotivationRules.Badge> = MotivationRules.BADGES

    /** 开关变化后重新对齐闹钟（关闭时可取消） */
    fun onEnabledChanged(on: Boolean) {
        if (!initialized) return
        enabled = on
        if (on) runCatching { MotivationAlarm.schedule(app) }
        else runCatching { MotivationAlarm.cancel(app) }
    }
}
