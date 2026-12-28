package com.latiao.reader

import android.app.Application
import android.net.Uri
import com.latiao.reader.data.collections.CollectionsStore
import com.latiao.reader.data.opds.OpdsRepository
import com.latiao.reader.data.repo.BookRepository
import com.latiao.reader.data.rss.RssDatabase
import com.latiao.reader.data.rss.RssImageStore
import com.latiao.reader.data.rss.RssRepository
import com.latiao.reader.data.rss.TranslationRepository
import com.latiao.reader.data.tts.TtsPlayer
import com.latiao.reader.util.MotivationManager
import com.latiao.reader.util.ReaderSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 跨页面的一次性跳转目标（书签 / 笔记 / 目录点击后回到阅读页使用） */
data class PendingJump(
    val bookId: Long,
    val chapterIndex: Int = 0,
    val blockIndex: Int = 0,
    val pageIndex: Int = 0
)

class ReaderApplication : Application() {

    lateinit var repository: BookRepository
        private set

    lateinit var settings: ReaderSettings
        private set

    lateinit var opds: OpdsRepository
        private set

    /** RSS 订阅与翻译（共用独立的 rss_reader.db） */
    lateinit var rss: RssRepository
        private set

    /** 合集（RSS 分类 + 书单，独立轻量存储，不进 Room，避免升级删库） */
    lateinit var collections: CollectionsStore
        private set

    /** RSS 头图 URL（同样是独立轻量存储，RssArticleEntity 一列都不加） */
    lateinit var rssImages: RssImageStore
        private set

    lateinit var translator: TranslationRepository
        private set

    /** 全局朗读控制器（阅读页与 RSS 文章页共用） */
    lateinit var tts: TtsPlayer
        private set

    var pendingJump: PendingJump? = null
    var pendingImport: Uri? = null

    /** 通知栏「已加入书架」点进来要打开的书；-1 表示没有 */
    private val _openRequests = kotlinx.coroutines.flow.MutableStateFlow(-1L)
    val openRequests: kotlinx.coroutines.flow.StateFlow<Long> = _openRequests

    /** 勋章通知点进来要打开勋章页；-1 表示没有 */
    private val _badgeOpenRequests = kotlinx.coroutines.flow.MutableStateFlow(0)
    val badgeOpenRequests: kotlinx.coroutines.flow.StateFlow<Int> = _badgeOpenRequests

    fun requestOpenBook(id: Long) {
        _openRequests.value = id
    }

    fun consumeOpenRequest() {
        _openRequests.value = -1L
    }

    fun requestOpenBadges() { _badgeOpenRequests.value = 1 }
    fun consumeBadgeRequest() { _badgeOpenRequests.value = 0 }

    override fun onCreate() {
        super.onCreate()
        // 崩溃报告运行在独立进程 :crash，跳过全部业务初始化，避免递归崩溃
        val proc = currentProcessName()
        if (proc == "com.latiao.reader:crash" || proc?.endsWith(":crash") == true) return

        installCrashHandler()
        repository = BookRepository(this)
        settings = ReaderSettings(this)
        opds = OpdsRepository(this, repository)
        collections = CollectionsStore(this)
        rssImages = RssImageStore(this)
        val rssDb = RssDatabase.get(this)
        rss = RssRepository(rssDb, collections, rssImages)
        translator = TranslationRepository(rssDb)
        tts = TtsPlayer(this)
        MotivationManager.init(this)

        // 首次启动的默认值注入：全部幂等，且不触碰用户已有数据。
        // 放在后台协程里，不阻塞首帧；分类与默认源只补缺失项。
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { repository.ensureBuiltinGuide() }
            runCatching { rss.seedDefaults() }
        }
    }

    private fun currentProcessName(): String? {
        // 优先用 /proc（不依赖 ActivityManager 权限），失败再退回 ActivityManager
        try {
            val cmd = java.io.File("/proc/self/cmdline").readBytes()
            val name = String(cmd, Charsets.UTF_8).split('\u0000').firstOrNull()
            if (!name.isNullOrEmpty()) return name
        } catch (_: Exception) {}
        return try {
            val am = getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            am?.runningAppProcesses?.firstOrNull { it.pid == android.os.Process.myPid() }?.processName
        } catch (e: Exception) { null }
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = java.io.StringWriter()
                throwable.printStackTrace(java.io.PrintWriter(sw))
                val verName = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" } catch (_: Exception) { "?" }
                val verCode = try { packageManager.getPackageInfo(packageName, 0).longVersionCode } catch (_: Exception) { -1L }
                val body = buildString {
                    append("阅书 Reader 崩溃报告\n")
                    append("时间: ").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())).append('\n')
                    append("线程: ").append(thread.name).append('\n')
                    append("设备: ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n')
                    append("Android: ").append(android.os.Build.VERSION.RELEASE).append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
                    append("版本: ").append(verName).append(" (code ").append(verCode).append(")\n\n")
                    append(sw.toString())
                }
                // 写入应用私有目录 + 公共 Download，尽力让用户在文件管理器里能找到
                val files = listOf(
                    java.io.File(filesDir, "crash_report.txt"),
                    java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "阅书_崩溃报告.txt")
                )
                for (f in files) {
                    try { f.parentFile?.mkdirs(); f.writeText(body, Charsets.UTF_8) } catch (_: Exception) {}
                }
                android.util.Log.e("ReaderCrash", body)
                // 正式版不弹崩溃页（旧版残留报告会误报）。日志静默写入文件，
                // 需要时可从 Download/阅书_崩溃报告.txt 或应用私有目录取用。
            } catch (_: Exception) {}
            // 交回系统默认处理，应用照常退出。
            previous?.uncaughtException(thread, throwable)
        }
    }
}
