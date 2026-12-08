package com.latiao.reader.ui.reader

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.latiao.reader.ReaderApplication
import com.latiao.reader.PendingJump
import com.latiao.reader.data.db.BookmarkEntity
import com.latiao.reader.data.db.NoteEntity
import com.latiao.reader.data.repo.BookRepository
import com.latiao.reader.model.Block
import com.latiao.reader.model.Book
import com.latiao.reader.model.BookType
import com.latiao.reader.model.ChapterContent
import com.latiao.reader.model.Locator
import com.latiao.reader.model.TocEntry
import com.latiao.reader.util.MotivationManager
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * 连续流里的一个块：带上它属于第几章、章内第几段，
 * 这样整本书可以拉成一个 List 直接翻页，跨章不再中断。
 */
data class FlatBlock(
    val key: String,
    val chapterIndex: Int,
    val blockIndex: Int,
    val block: Block,
    val chapterTitle: String
)

data class ReaderUiState(
    val book: Book? = null,
    val chapter: ChapterContent? = null,
    val chapterTitle: String = "",
    val toc: List<TocEntry> = emptyList(),
    val chapterCount: Int = 1,
    val loading: Boolean = true,
    val error: String? = null,
    /** 全书连续流（跨章） */
    val flat: List<FlatBlock> = emptyList(),
    /** 全书是否已经全部加载进流里 */
    val flatReady: Boolean = false,
    /** 需要滚动到的块 key（用户主动跳转：目录 / 书签 / 进度条） */
    val scrollKey: String? = null,
    val scrollKeyToken: Int = 0,
    /** 启动时要还原的块 key。命中或兜底后由 onRestored() 清空 */
    val restoreKey: String? = null,
    /** 每次连续流长度变化且尚未还原时递增，驱动 UI 重试定位 */
    val restoreToken: Int = 0,
    /** 块 key 始终找不到时（章节结构变化），按总进度兜底定位 */
    val restoreRatio: Float = 0f,
    /** PDF 需要滚动到的页码 */
    val scrollPage: Int = 0,
    val pageToken: Int = 0,
    val message: String? = null,
    /** 正文加载失败原因（非空时 UI 显示错误而非白屏） */
    val contentError: String? = null
)

class ReaderViewModel(
    application: Application,
    private val bookId: Long
) : AndroidViewModel(application) {

    private val app = application as ReaderApplication
    private val repo: BookRepository = app.repository

    /** 诊断文件每次打开只写一次，保留第一次（最完整）的解析轨迹 */
    private var epubDiagWritten = false
    private fun maybeWriteEpubDiag(reason: String) {
        if (epubDiagWritten) return
        val b = book ?: return
        if (b.type != BookType.EPUB) return
        val hasErrorBlock = uiState.flat.any { fb ->
            val t = (fb.block as? Block.Text)?.text.orEmpty()
            t.startsWith("章节文件读取失败") || t.startsWith("读取章节出错") ||
                t.startsWith("EPUB 目录为空") || t.startsWith("此章节没有可显示的文字内容")
        }
        if (!hasErrorBlock && uiState.contentError == null) return
        epubDiagWritten = true
        com.latiao.reader.util.Diagnostic.writeEpubLog(app, reason)
    }

    var uiState by mutableStateOf(ReaderUiState())
        private set

    private var book: Book? = null
    private var current: Locator = Locator()
    /** 已加载的章节：chapterIndex -> 内容 */
    private val loaded = LinkedHashMap<Int, ChapterContent>()
    private val mutex = Mutex()
    /** 当前视口顶部所在的连续流下标，书签/笔记摘录用 */
    private var currentFlatIndex: Int = 0

    // ------------------------------------------------------------------ 进度可靠性门闩
    //
    // 曾有四类丢进度，全部源于「进度被不该写的时机写掉」：
    //   1. 书还在异步解析时，滚动监听就发出 firstVisibleItemIndex=0，
    //      防抖到点后把「还没初始化的 Locator()」写回数据库，抹掉真实进度；
    //   2. 每次防抖都 launch 一个独立写库协程，旧值可能后于新值落库，进度回退；
    //   3. 退出时最后一次滚动没过防抖窗口，且 viewModelScope 随即被取消；
    //   4. 还原滚动还没完成，firstVisibleItemIndex=0 被当成真实位置上报并写库。
    // 下面四个门闩 + 版本仲裁 + 即时镜像逐一堵住它们。

    /** 已从存储读到进度并装进 current。false 时任何写库一律拒绝 */
    @Volatile private var hydrated = false
    /** 已把列表滚动到还原位置。false 时 firstVisibleItemIndex 是假位置，不上报 */
    @Volatile private var restored = false
    /** current 被一次有效阅读动作更新过。从库里读回来的原值不需要反写 */
    @Volatile private var dirty = false
    /** 每次位置变更递增，写库时校验，杜绝并发协程乱序覆盖 */
    private val revision = AtomicLong(0L)
    private val persistMutex = Mutex()
    @Volatile private var lastPersistedRevision = -1L
    /** 本次打开是否已记过「读完一本」，防止滚动到第 100% 后反复计数 */
    private var finishNotified = false

    /** 劝学：进度首次到达末尾时记一本 + 页数（EPUB/TXT 按章节估算，PDF 用真实页码） */
    private fun noteFinishedIfNeeded(ratio: Float) {
        if (finishNotified || ratio < 0.999f) return
        finishNotified = true
        val pages = when (book?.type) {
            BookType.PDF -> current.pageIndex.coerceAtLeast(1)
            else -> (uiState.chapterCount.coerceAtLeast(1) * 12)
        }
        MotivationManager.onBookFinished(pages)
    }

    val isRestored: Boolean get() = restored

    val bookmarks: StateFlow<List<BookmarkEntity>> =
        repo.bookmarks(bookId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val notes: StateFlow<List<NoteEntity>> =
        repo.notes(bookId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            val b = repo.getBook(bookId)
            if (b == null) {
                uiState = uiState.copy(loading = false, error = "书籍不存在或已被删除")
                return@launch
            }
            book = b
            // 主存储与即时镜像取较新的一份：上次退出时 Room 的异步写没赶上也能还原。
            // 仲裁本身若因存储异常失败，降级到 Room 原值，绝不让阅读页卡在「正在打开」。
            val saved = runCatching { repo.resolveProgress(b) }.getOrElse {
                Locator(
                    chapterIndex = b.chapterIndex,
                    blockIndex = b.blockIndex,
                    pageIndex = b.pageIndex,
                    ratio = b.ratio
                )
            }
            var tocError: String? = null
            val toc = runCatching { repo.loadToc(b) }
                .onFailure { tocError = it.message }
                .getOrDefault(emptyList())
            val count = runCatching { repo.chapterCount(b) }.getOrDefault(1)
            val safeCount = count.coerceAtLeast(1)
            // 坏进度可能越界，收敛到合法章节
            val safeChapter = saved.chapterIndex.coerceIn(0, safeCount - 1).coerceAtLeast(0)
            current = Locator(
                chapterIndex = safeChapter,
                blockIndex = saved.blockIndex.coerceAtLeast(0),
                pageIndex = saved.pageIndex,
                ratio = saved.ratio.coerceIn(0f, 1f)
            )
            // 门闩必须放在 current 装好之后：在此之前 hydrated=false，写库全部被拒
            hydrated = true
            uiState = uiState.copy(
                book = b,
                toc = toc,
                chapterCount = safeCount,
                loading = false,
                scrollPage = current.pageIndex,
                pageToken = uiState.pageToken + 1,
                restoreRatio = current.ratio,
                contentError = tocError
            )
            if (b.type == BookType.PDF) return@launch

            // 先把当前章读出来，尽快显示内容；失败则依次尝试其它章，绝不空手
            var loadedIndex = -1
            var lastError: String? = null
            val candidates = listOf(safeChapter) + (0 until safeCount).filter { it != safeChapter }.take(5)
            for (idx in candidates) {
                val result = runCatching { repo.loadChapter(b, idx) }
                val c = result.getOrNull()
                if (c != null && c.blocks.isNotEmpty()) {
                    mutex.withLock { loaded[idx] = c }
                    loadedIndex = idx
                    break
                }
                lastError = result.exceptionOrNull()?.message
                    ?: if (c != null) "第 ${idx + 1} 章无正文" else "读取失败"
            }
            if (loadedIndex >= 0) {
                // 只更新显示用标题，绝不改写 chapterIndex：
                // 首章兜底到别的章节时，用户的进度定位点必须原样保留，不能被写坏
                current = current.copy(chapterTitle = loaded[loadedIndex]?.title.orEmpty())
            } else {
                uiState = uiState.copy(contentError = lastError ?: "未能读取任何章节")
            }
            emitFlat()
            // 还原目标单独交给 UI：命中失败会随连续流增长不断重试，
            // 全部加载完仍找不到才按总进度兜底，绝不静默停在开头
            uiState = uiState.copy(
                restoreKey = keyOf(current.chapterIndex, current.blockIndex),
                restoreToken = uiState.restoreToken + 1
            )
            // 诊断落盘：错误块也算失败，不能因为「有块」就误判为成功而不写日志
            maybeWriteEpubDiag("阅读页首章加载后出现错误块")

            // 后台把其余章节陆续接进连续流
            launch { loadRest(b) }
        }
    }

    // ------------------------------------------------------------------ 连续流

    private fun keyOf(chapter: Int, block: Int) = "c${chapter}b${block}"

    private fun rebuildFlat(): List<FlatBlock> {
        val out = ArrayList<FlatBlock>(loaded.size * 40)
        loaded.keys.sorted().forEach { ch ->
            val c = loaded[ch] ?: return@forEach
            c.blocks.forEach { blk ->
                out.add(FlatBlock(keyOf(ch, blk.index), ch, blk.index, blk, c.title))
            }
        }
        return out
    }

    private fun emitFlat(scrollToKey: String? = null) {
        val flat = rebuildFlat()
        // 还没还原时，只要连续流变长就再给 UI 一次定位机会（后台章节是陆续接进来的）
        val retry = uiState.restoreKey != null && flat.size != uiState.flat.size
        uiState = uiState.copy(
            flat = flat,
            chapter = loaded[current.chapterIndex],
            chapterTitle = loaded[current.chapterIndex]?.title ?: current.chapterTitle,
            scrollKey = scrollToKey ?: uiState.scrollKey,
            scrollKeyToken = if (scrollToKey != null) uiState.scrollKeyToken + 1 else uiState.scrollKeyToken,
            restoreToken = if (retry) uiState.restoreToken + 1 else uiState.restoreToken
        )
    }

    private suspend fun ensureChapter(index: Int): Boolean {
        val b = book ?: return false
        val clamped = index.coerceIn(0, (uiState.chapterCount - 1).coerceAtLeast(0))
        return mutex.withLock {
            if (loaded.containsKey(clamped)) return@withLock true
            val c = runCatching { repo.loadChapter(b, clamped) }
                .onFailure { android.util.Log.w("ReaderVM", "ensureChapter($clamped) 失败: ${it.message}") }
                .getOrNull() ?: return@withLock false
            // 即便该章只有错误提示块也存下来，避免反复重试
            loaded[clamped] = c
            true
        }
    }

    /** 后台把其余章节依次接进流里（只向后追加，不会打断当前阅读位置） */
    private suspend fun loadRest(b: Book) {
        try {
            val total = uiState.chapterCount
            // 从已加载的最大章节之后开始；若一章都没加载成功，则从 0 开始兜底
            val anchor = mutex.withLock { loaded.keys.maxOrNull() }
            val start = (anchor ?: -1)
            var lastEmit = 0L
            var failures = 0
            for (i in start + 1 until total) {
                if (!ensureChapter(i)) failures++
                val now = System.currentTimeMillis()
                if (now - lastEmit > 300) {
                    lastEmit = now
                    emitFlat()
                }
            }
            // 若前面还有未加载的章节（首章从中间开始时），补上
            val minLoaded = mutex.withLock { loaded.keys.minOrNull() }
            if (minLoaded != null && minLoaded > 0) {
                for (i in 0 until minLoaded) {
                    ensureChapter(i)
                }
            }
            emitFlat()
            // 一章都没进来时给出可见错误
            if (mutex.withLock { loaded.isEmpty() } && b.type == BookType.EPUB) {
                uiState = uiState.copy(contentError = "全部 $total 章均无法加载（失败 $failures 次）")
            }
            // 有错误块就写诊断（覆盖「每章都返回错误文字块」这种伪成功场景）
            maybeWriteEpubDiag("loadRest 结束后发现错误块（失败 $failures 次）")
        } finally {
            // 无论后台加载是否异常都要收口：否则还原目标永远等不到最后一次重试机会，
            // restored 一直为 false，用户滚动反而不会被记录。
            // 块 key 始终找不到时由 UI 按总进度兜底，绝不静默停在开头。
            uiState = uiState.copy(
                flatReady = true,
                restoreToken = if (uiState.restoreKey != null) uiState.restoreToken + 1 else uiState.restoreToken
            )
        }
    }

    /**
     * 往前接一章。返回新增的块数 —— 因为是在列表头部插入，
     * UI 必须按这个数量把滚动位置补回来，否则画面会跳。
     * 已经在第一章、或还原滚动还没完成时返回 0。
     */
    suspend fun loadPreviousChapter(): Int {
        if (!restored) return 0
        val b = book ?: return 0
        val min = mutex.withLock { loaded.keys.minOrNull() } ?: return 0
        val target = min - 1
        if (target < 0 || loaded.containsKey(target)) return 0
        val c = runCatching { repo.loadChapter(b, target) }.getOrNull() ?: return 0
        mutex.withLock { loaded[target] = c }
        emitFlat()
        return c.blocks.size
    }

    /** 滚到接近末尾时兜底加载下一章（后台任务还没跑到这里的情况） */
    fun ensureAhead(lastVisible: Int) {
        if (uiState.flatReady) return
        if (lastVisible < uiState.flat.size - 8) return
        viewModelScope.launch {
            val next = (loaded.keys.maxOrNull() ?: 0) + 1
            if (next < uiState.chapterCount) {
                ensureChapter(next)
                emitFlat()
            }
        }
    }

    // ------------------------------------------------------------------ 章节切换

    fun loadChapter(index: Int, block: Int = 0) {
        if (book?.type == BookType.PDF) return
        viewModelScope.launch {
            ensureChapter(index)
            current = current.copy(
                chapterIndex = index,
                blockIndex = block,
                chapterTitle = loaded[index]?.title.orEmpty()
            )
            cancelRestore()
            markDirty()
            emitFlat(scrollToKey = keyOf(index, block))
            persist()
        }
    }

    fun nextChapter() {
        val next = current.chapterIndex + 1
        if (next >= uiState.chapterCount) {
            uiState = uiState.copy(message = "已经是最后一章")
            return
        }
        loadChapter(next, 0)
    }

    fun prevChapter() {
        val prev = current.chapterIndex - 1
        if (prev < 0) {
            uiState = uiState.copy(message = "已经是第一章")
            return
        }
        loadChapter(prev, 0)
    }

    fun jumpTo(entry: TocEntry) {
        val b = book ?: return
        when (b.type) {
            BookType.EPUB -> loadChapter(entry.chapterIndex, entry.blockIndex)
            BookType.TXT, BookType.MD -> {
                current = current.copy(blockIndex = entry.blockIndex)
                cancelRestore()
                markDirty()
                uiState = uiState.copy(
                    scrollKey = keyOf(0, entry.blockIndex),
                    scrollKeyToken = uiState.scrollKeyToken + 1
                )
                persist()
            }
            BookType.PDF -> Unit
        }
    }

    /** 进度条拖动：按连续流下标跳转（EPUB 跨章也能精确落点） */
    fun jumpToFlat(index: Int) {
        val flat = uiState.flat
        if (flat.isEmpty()) return
        val item = flat[index.coerceIn(0, flat.lastIndex)]
        current = current.copy(
            chapterIndex = item.chapterIndex,
            blockIndex = item.blockIndex,
            chapterTitle = item.chapterTitle,
            ratio = (index.coerceIn(0, flat.lastIndex).toFloat() / (flat.size - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        )
        cancelRestore()
        markDirty()
        uiState = uiState.copy(
            chapter = loaded[item.chapterIndex],
            chapterTitle = item.chapterTitle,
            scrollKey = item.key,
            scrollKeyToken = uiState.scrollKeyToken + 1
        )
        persist()
    }

    fun jumpToPage(page: Int) {
        current = current.copy(pageIndex = page)
        cancelRestore()
        markDirty()
        uiState = uiState.copy(scrollPage = page, pageToken = uiState.pageToken + 1)
        persist()
    }

    fun consumePendingJump() {
        val jump = app.pendingJump ?: return
        if (jump.bookId != bookId || book == null) return
        app.pendingJump = null
        when (book?.type) {
            BookType.EPUB -> loadChapter(jump.chapterIndex, jump.blockIndex)
            BookType.TXT, BookType.MD -> {
                current = current.copy(blockIndex = jump.blockIndex)
                cancelRestore()
                markDirty()
                uiState = uiState.copy(
                    scrollKey = keyOf(0, jump.blockIndex),
                    scrollKeyToken = uiState.scrollKeyToken + 1
                )
                persist()
            }
            BookType.PDF -> jumpToPage(jump.pageIndex)
            null -> Unit
        }
    }

    // ------------------------------------------------------------------ 进度

    /** 进度条拖动：按「章 + 章内比例」定位，比按块数更稳（块数会随后台加载变化） */
    fun seekTo(ratio: Float) {
        viewModelScope.launch {
            val total = uiState.chapterCount
            if (total <= 1) {
                val last = (uiState.flat.size - 1).coerceAtLeast(0)
                jumpToFlat((ratio * last).toInt().coerceIn(0, last))
                return@launch
            }
            val f = (ratio * total).coerceIn(0f, total - 0.0001f)
            val ch = f.toInt().coerceIn(0, total - 1)
            val frac = f - ch
            if (!ensureChapter(ch)) return@launch
            val blocks = (loaded[ch]?.blocks?.size ?: 1).coerceAtLeast(1)
            val blk = (frac * blocks).toInt().coerceIn(0, blocks - 1)
            loadChapter(ch, blk)
        }
    }

    /** 滚动时上报：连续流下标 → 章 / 段 / 总进度 */
    fun reportFlatPosition(flatIndex: Int) {
        // 还原完成前的 firstVisibleItemIndex=0 是列表初始位置，不是阅读位置
        if (!hydrated || !restored) return
        val flat = uiState.flat
        if (flat.isEmpty()) return
        currentFlatIndex = flatIndex.coerceIn(0, flat.lastIndex)
        val item = flat[currentFlatIndex]
        // 进度按「章 + 章内比例」算，后台陆续接章时百分比不会乱跳
        val total = uiState.chapterCount.coerceAtLeast(1)
        val inChapter = (loaded[item.chapterIndex]?.blocks?.size ?: 1).coerceAtLeast(1)
        val ratio = if (total > 1) {
            ((item.chapterIndex + item.blockIndex.toFloat() / inChapter) / total).coerceIn(0f, 1f)
        } else {
            (currentFlatIndex.toFloat() / (flat.size - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        }
        current = Locator(
            chapterIndex = item.chapterIndex,
            blockIndex = item.blockIndex,
            pageIndex = current.pageIndex,
            chapterTitle = item.chapterTitle,
            ratio = ratio
        )
        markDirty()
        noteFinishedIfNeeded(ratio)
        if (item.chapterIndex != uiState.chapter?.index) {
            uiState = uiState.copy(chapter = loaded[item.chapterIndex], chapterTitle = item.chapterTitle)
        }
    }

    fun reportPosition(
        chapterIndex: Int = current.chapterIndex,
        blockIndex: Int = current.blockIndex,
        pageIndex: Int = current.pageIndex,
        ratio: Float = current.ratio,
        chapterTitle: String = current.chapterTitle
    ) {
        if (!hydrated || !restored) return
        current = Locator(chapterIndex, blockIndex, pageIndex, chapterTitle, ratio)
        markDirty()
        noteFinishedIfNeeded(ratio)
    }

    /** 主动跳转本身就是最终定位，取消尚未完成的启动还原 */
    private fun cancelRestore() {
        restored = true
        if (uiState.restoreKey != null) {
            uiState = uiState.copy(restoreKey = null)
        }
    }

    /**
     * 标记 current 被一次有效阅读动作改变：
     * 允许落库、推进版本号、并立即写入不依赖协程的即时镜像。
     */
    private fun markDirty() {
        if (!hydrated) return
        dirty = true
        revision.incrementAndGet()
        repo.saveProgressImmediate(bookId, current)
    }

    /** UI 已把列表滚动到还原位置，此后 firstVisibleItemIndex 才是真实阅读位置 */
    fun onRestored() {
        if (restored) return
        restored = true
        if (uiState.restoreKey != null) {
            uiState = uiState.copy(restoreKey = null)
        }
        persist()
    }

    /**
     * 把当前进度写回主存储。版本仲裁保证只有最新状态能落库，
     * NonCancellable 保证退出时协程被取消也能写完最后一次。
     */
    fun persist() {
        if (!hydrated || !dirty) return
        val rev = revision.get()
        if (rev <= lastPersistedRevision) return
        val snapshot = current
        viewModelScope.launch {
            persistMutex.withLock {
                // 期间又有更新的位置：放弃这次旧写，避免旧值后落库造成进度回退
                if (rev != revision.get() || rev <= lastPersistedRevision) return@withLock
                withContext(NonCancellable) {
                    runCatching { repo.saveProgress(bookId, snapshot) }
                }
                lastPersistedRevision = rev
            }
        }
    }

    /**
     * 离开阅读页 / 切后台：先把即时镜像同步刷盘（不依赖任何协程作用域，
     * 进程随后被系统回收也不会丢），再尽力补齐主存储。
     */
    fun flush() {
        if (hydrated && dirty) {
            val snapshot = current
            val rev = revision.get()
            repo.saveProgressImmediate(bookId, snapshot)
            repo.flushProgress()
            viewModelScope.launch {
                persistMutex.withLock {
                    if (rev < lastPersistedRevision) return@withLock
                    withContext(NonCancellable) {
                        runCatching { repo.saveProgress(bookId, snapshot) }
                    }
                    lastPersistedRevision = rev
                }
            }
        } else {
            repo.flushProgress()
        }
    }

    // ------------------------------------------------------------------ 书签 / 笔记

    fun currentLocator(): Locator = current

    /** 当前视口顶部那段文字，用作书签/笔记的默认摘录 */
    fun currentExcerpt(): String {
        val item = uiState.flat.getOrNull(currentFlatIndex) ?: return ""
        return (item.block as? Block.Text)?.text?.take(80) ?: ""
    }

    fun addBookmark(excerpt: String) {
        viewModelScope.launch {
            val ok = repo.addBookmark(bookId, current, excerpt.take(120))
            uiState = uiState.copy(message = if (ok) "已添加书签" else "这个位置已经有书签了")
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch { repo.deleteBookmark(id) }
    }

    fun addNote(quote: String, content: String) {
        viewModelScope.launch {
            repo.addNote(bookId, current, quote.take(300), content)
            uiState = uiState.copy(message = "笔记已保存")
        }
    }

    fun updateNote(note: NoteEntity, quote: String, content: String) {
        viewModelScope.launch {
            repo.updateNote(note.copy(quote = quote, content = content))
            uiState = uiState.copy(message = "笔记已更新")
        }
    }

    fun deleteNote(note: NoteEntity) {
        viewModelScope.launch { repo.deleteNote(note) }
    }

    fun consumeMessage() {
        uiState = uiState.copy(message = null)
    }

    fun requestJumpToBookmark(item: BookmarkEntity) {
        app.pendingJump = PendingJump(
            bookId = item.bookId,
            chapterIndex = item.chapterIndex,
            blockIndex = item.blockIndex,
            pageIndex = item.pageIndex
        )
    }

    fun requestJumpToNote(item: NoteEntity) {
        app.pendingJump = PendingJump(
            bookId = item.bookId,
            chapterIndex = item.chapterIndex,
            blockIndex = item.blockIndex,
            pageIndex = item.pageIndex
        )
    }
}

@Suppress("UNCHECKED_CAST")
class ReaderViewModelFactory(
    private val application: Application,
    private val bookId: Long
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        ReaderViewModel(application, bookId) as T
}
