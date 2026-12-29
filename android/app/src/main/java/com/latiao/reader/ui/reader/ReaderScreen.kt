package com.latiao.reader.ui.reader
import com.latiao.reader.ui.theme.PressIconButton

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NavigateBefore
import androidx.compose.material.icons.filled.NavigateNext
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.latiao.reader.ReaderApplication
import com.latiao.reader.model.Block
import com.latiao.reader.model.BookType
import com.latiao.reader.model.TocEntry
import com.latiao.reader.ui.note.NoteEditorDialog
import com.latiao.reader.ui.settings.SettingsPage
import com.latiao.reader.ui.settings.fontFamilyOf
import com.latiao.reader.ui.theme.ReaderPalette
import com.latiao.reader.ui.theme.paletteOf
import com.latiao.reader.ui.toc.TocSheet
import com.latiao.reader.util.MotivationManager
import com.latiao.reader.util.PageMode
import com.latiao.reader.util.ReaderPrefs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

@Composable
fun readerViewModel(bookId: Long): ReaderViewModel {
    val application = LocalContext.current.applicationContext as android.app.Application
    return viewModel(
        key = "reader_$bookId",
        factory = remember(bookId) { ReaderViewModelFactory(application, bookId) }
    )
}

@Composable
fun ReaderScreen(
    vm: ReaderViewModel,
    onBack: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenShelf: () -> Unit
) {
    val state = vm.uiState
    val book = state.book
    // 正文由「章节文件读取失败」等错误块主导时，集中显示一句提示，而不是铺满一列错误
    val errorDominated = book?.type == com.latiao.reader.model.BookType.EPUB &&
        state.flat.isNotEmpty() &&
        state.flat.all { fb ->
            val t = (fb.block as? com.latiao.reader.model.Block.Text)?.text.orEmpty()
            t.startsWith("章节文件读取失败") || t.startsWith("读取章节出错") ||
                t.startsWith("EPUB 目录为空") || t.startsWith("此章节没有可显示的文字内容")
        }
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApplication
    val prefs by app.settings.prefs.collectAsState(initial = ReaderPrefs())
    val palette = paletteOf(prefs.readerBg)

    var chromeVisible by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showNoteEditor by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showTts by remember { mutableStateOf(false) }

    // 朗读设置：把音色/氛围/缓存上限同步给全局播放器
    LaunchedEffect(prefs.ttsVoiceId, prefs.ttsMood, prefs.ttsCacheLimit) {
        app.tts.configure(
            voice = com.latiao.reader.data.tts.TtsVoices.byId(prefs.ttsVoiceId).short,
            mood = prefs.ttsMood,
            cacheLimit = prefs.ttsCacheLimit
        )
    }
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }

    /** 回退到「包含该字符的那一句」的句首，避免从半句话或屏幕外的段首开始读 */
    fun visibleSentenceStart(text: String, cut: Int): Int {
        if (cut <= 0) return 0
        var i = cut.coerceAtMost(text.length)
        while (i > 0 && text[i - 1] !in "。！？!?；;\n") i--
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    /** 从「当前页面展示的第一句话」开始，拼出可朗读正文（跨已加载章节的连续流） */
    fun currentReadText(): String {
        val flat = state.flat
        if (flat.isEmpty()) return ""
        val top = listState.layoutInfo.visibleItemsInfo.firstOrNull()
        val start = (top?.index ?: listState.firstVisibleItemIndex).coerceIn(0, flat.size - 1)
        val sb = StringBuilder()
        for (i in start until flat.size) {
            val text = (flat[i].block as? com.latiao.reader.model.Block.Text)?.text ?: continue
            val piece = if (i == start && top != null && top.offset < 0 && top.size > 0) {
                // 顶部这一块被滚掉了一部分：按可见比例估算起点，再回退到该句句首
                val ratio = (-top.offset.toFloat() / top.size.toFloat()).coerceIn(0f, 0.95f)
                val cut = (text.length * ratio).toInt()
                text.substring(visibleSentenceStart(text, cut))
            } else text
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(piece)
        }
        return sb.toString().trim()
    }
    var pdfPageCount by remember { mutableIntStateOf(0) }
    /** 阅读区可视高度（px），一次「翻页」= 滚动这么多 */
    var viewportHeight by remember { mutableFloatStateOf(0f) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val selectionColors = TextSelectionColors(
        handleColor = if (palette.isDark) Color(0xFF9FA8DA) else Color(0xFF3F51B5),
        backgroundColor = palette.highlight
    )

    // 朗读状态：当前句文本用于正文高亮与定位
    val ttsState by app.tts.state.collectAsState()
    val ttsSentence = ttsState.currentText
    /** 当前朗读句落在哪个正文块里（用文本前缀匹配，跨块与硬切都能兼容） */
    val ttsTargetIndex = remember(ttsSentence, state.flat) {
        if (ttsSentence.isBlank()) -1
        else {
            val needle = ttsSentence.trim().take(12)
            state.flat.indexOfFirst { fb ->
                (fb.block as? com.latiao.reader.model.Block.Text)?.text?.contains(needle) == true
            }
        }
    }
    val ttsTargetKey = state.flat.getOrNull(ttsTargetIndex)?.key
    // 朗读跟随：当前句滚出可视区时，正文自动跟过去，看到哪里就是读到哪里
    LaunchedEffect(ttsTargetIndex, ttsState.speaking, ttsState.hidden) {
        if (!ttsState.speaking || ttsTargetIndex < 0) return@LaunchedEffect
        val info = listState.layoutInfo.visibleItemsInfo
        if (info.isEmpty()) return@LaunchedEffect
        val first = info.first().index
        val last = info.last().index
        if (ttsTargetIndex < first + 1 || ttsTargetIndex > last - 1) {
            listState.animateScrollToItem((ttsTargetIndex - 1).coerceAtLeast(0))
        }
    }

    /** 按下朗读按钮：总是从当前页面展示的第一句话开始 */
    fun openReadAloud() {
        val txt = currentReadText()
        if (txt.isBlank()) {
            scope.launch { snackbarHostState.showSnackbar("当前页面没有可朗读的内容") }
            return
        }
        app.tts.configure(
            voice = com.latiao.reader.data.tts.TtsVoices.byId(prefs.ttsVoiceId).short,
            mood = prefs.ttsMood,
            cacheLimit = prefs.ttsCacheLimit
        )
        val key = "book:${book?.id ?: 0}|from:${listState.firstVisibleItemIndex}|${txt.take(80)}"
        app.tts.speak(txt, key)
        showTts = true
    }

    // 书签 / 笔记跳转：等书读出来再消费，避免 book 还是 null 时把一次性跳转吞掉
    LaunchedEffect(book?.id) { if (book != null) vm.consumePendingJump() }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    // 用户主动跳转（目录 / 书签 / 进度条）：与启动还原分开，互不干扰
    LaunchedEffect(state.scrollKeyToken, book?.id) {
        val key = state.scrollKey ?: return@LaunchedEffect
        val idx = state.flat.indexOfFirst { it.key == key }
        if (idx >= 0) listState.scrollToItem(idx)
    }

    // 还原上次阅读位置：连续流是后台陆续接章的，命中失败就一直重试；
    // 全书加载完仍找不到（章节结构变化）时按总进度兜底，绝不静默停在开头。
    LaunchedEffect(state.restoreToken, book?.id) {
        val key = state.restoreKey ?: return@LaunchedEffect
        val flat = state.flat
        val idx = flat.indexOfFirst { it.key == key }
        when {
            idx >= 0 -> {
                listState.scrollToItem(idx)
                vm.onRestored()
            }
            state.flatReady && flat.isNotEmpty() -> {
                val last = flat.lastIndex
                listState.scrollToItem((state.restoreRatio * last).toInt().coerceIn(0, last))
                vm.onRestored()
            }
            // 否则保留 restoreKey，下一次连续流变长时再试
        }
    }

    // 滚动时上报进度（文本类书籍走连续流）。
    // ViewModel 有 hydrated / restored 门闩，还原完成前的 0 不会被当成阅读位置。
    LaunchedEffect(listState, book?.id, book?.type) {
        if (book == null || book.type == BookType.PDF) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collectLatest { index ->
                vm.reportFlatPosition(index)
                vm.ensureAhead(index + 12)
            }
    }

    // 进度写入主存储（防抖）。即时镜像已在每次位置上报时同步写好，
    // 因此即使这次防抖没赶上、或退出时协程被取消，进度也不会丢。
    LaunchedEffect(listState, book?.id) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .debounce(350)
            .collectLatest { vm.persist() }
    }

    // 滑到最顶时往前续一章，并把滚动位置补回去（避免内容跳动）。
    // 还原滚动完成前不参与，否则会与还原协程抢同一个 listState，把位置冲掉。
    LaunchedEffect(listState, book?.id, book?.type) {
        if (book == null || book.type == BookType.PDF) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collectLatest { index ->
                if (!vm.isRestored) return@collectLatest
                if (index <= 2) {
                    val added = vm.loadPreviousChapter()
                    if (added > 0) listState.scrollToItem(index + added)
                }
            }
    }

    // 翻页：文本按可视高度滚一屏；PDF 按整页跳
    val turnPage: (Int) -> Unit = { dir ->
        if (book?.type == BookType.PDF && pdfPageCount > 0) {
            val p = (listState.firstVisibleItemIndex + dir).coerceIn(0, pdfPageCount - 1)
            vm.jumpToPage(p)
        } else {
            scope.launch {
                val h = viewportHeight
                if (h > 0f) {
                    val before = listState.firstVisibleItemIndex
                    listState.animateScrollBy(h * 0.92f * dir)
                    // 已经滚不动了：连续流还没接上时兜底补一章
                    if (listState.firstVisibleItemIndex == before) {
                        vm.ensureAhead(state.flat.size)
                    }
                }
            }
        }
    }

    // 统一的进度跳转逻辑（底部栏与悬浮球共用）
    val onRatioChange: (Float) -> Unit = { value ->
        when (book?.type) {
            BookType.PDF -> {
                if (pdfPageCount > 0) {
                    vm.jumpToPage((value * pdfPageCount).toInt().coerceIn(0, pdfPageCount - 1))
                }
            }
            else -> vm.seekTo(value.coerceIn(0f, 1f))
        }
    }

    // 离开阅读页 / 切后台 / 锁屏：把进度同步刷盘。
    // 只靠 onDispose 不够 —— 按 Home 键时 composition 并不销毁，而 ViewModel 的
    // 协程可能已被取消；即时镜像的同步 commit 不依赖任何协程作用域。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) vm.flush()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.flush()
        }
    }

    // 劝学：阅读会话计时（只累计前台阅读时间，满 60 秒才算有效阅读）。
    // RSS 文章页不走本组件，天然不计入。
    DisposableEffect(lifecycleOwner) {
        var resumeAt = System.currentTimeMillis()
        var accumulated = 0L
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumeAt = System.currentTimeMillis()
                Lifecycle.Event.ON_PAUSE -> if (resumeAt > 0) {
                    accumulated += System.currentTimeMillis() - resumeAt
                    resumeAt = 0L
                }
                Lifecycle.Event.ON_STOP -> {
                    if (resumeAt > 0) {
                        accumulated += System.currentTimeMillis() - resumeAt
                        resumeAt = 0L
                    }
                    MotivationManager.commitSession(accumulated)
                    accumulated = 0L
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            if (resumeAt > 0) accumulated += System.currentTimeMillis() - resumeAt
            MotivationManager.commitSession(accumulated)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 屏幕常亮
    DisposableEffect(prefs.keepScreenOn) {
        val activity = context.findActivity()
        if (prefs.keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewportHeight = it.height.toFloat() }
                .readerPagingGestures(
                    pageMode = prefs.pageMode,
                    onPage = turnPage,
                    onTapCenter = { chromeVisible = !chromeVisible }
                )
        ) {
            when {
                state.loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("正在打开…", color = palette.muted)
                    }
                }
                book == null -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(state.error ?: "打开失败", color = palette.muted)
                    }
                }
                book.type == BookType.PDF -> {
                    PdfReaderContent(
                        book = book,
                        listState = listState,
                        palette = palette,
                        scrollPage = state.scrollPage,
                        pageToken = state.pageToken,
                        onRestored = vm::onRestored,
                        onPageCount = { pdfPageCount = it },
                        onPageChanged = { page ->
                            val ratio = if (pdfPageCount > 0) (page + 1f) / pdfPageCount else 0f
                            vm.reportPosition(pageIndex = page, ratio = ratio, chapterTitle = "第 ${page + 1} 页")
                            vm.persist()
                        }
                    )
                }
                errorDominated -> {
                    Box(
                        Modifier.fillMaxSize().padding(horizontal = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("正文读取失败", color = palette.title, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "章节文件在书内找不到，已尝试自动匹配但仍失败。",
                                color = palette.muted,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "诊断详情：手机内部存储/Download/阅书_EPUB诊断.txt",
                                color = palette.muted,
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }
                state.flat.isEmpty() && !state.flatReady -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("正在解析正文…", color = palette.muted)
                    }
                }
                state.flat.isEmpty() -> {
                    // 正文为空：显示明确原因，不再纯白屏；诊断已写入 Download/阅书_EPUB诊断.txt
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("无法显示正文", color = palette.title, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(10.dp))
                            Text(
                                state.contentError ?: "这本书暂时无法打开，请删除后重新导入。",
                                color = palette.muted,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "诊断详情见 Download/阅书_EPUB诊断.txt",
                                color = palette.muted,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
                else -> {
                    CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
                        SelectionContainer {
                            TextReaderContent(
                                flat = state.flat,
                                book = book,
                                listState = listState,
                                palette = palette,
                                prefs = prefs,
                                ttsTargetKey = ttsTargetKey,
                                ttsSentence = ttsSentence
                            )
                        }
                    }
                }
            }
        }

        // 顶部栏
        AnimatedVisibility(
            visible = chromeVisible,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut()
        ) {
            ReaderTopBar(
                title = book?.title.orEmpty(),
                subtitle = if (book?.type == BookType.PDF) "第 ${vm.currentLocator().pageIndex + 1} 页"
                else state.chapterTitle,
                palette = palette,
                onBack = onBack,
                onOpenBookmarks = onOpenBookmarks,
                onOpenNotes = onOpenNotes,
                onOpenShelf = onOpenShelf,
                onOpenSettings = { showSettings = true },
                onReadAloud = { openReadAloud() },
                menuExpanded = menuExpanded,
                onMenuToggle = { menuExpanded = it }
            )
        }

        // 底部栏
        AnimatedVisibility(
            visible = chromeVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            ReaderBottomBar(
                palette = palette,
                ratio = vm.currentLocator().ratio,
                isPdf = book?.type == BookType.PDF,
                chapterCount = state.chapterCount,
                onRatioChange = onRatioChange,
                onOpenToc = { showToc = true },
                onPrev = vm::prevChapter,
                onNext = vm::nextChapter,
                onOpenSettings = { showSettings = true },
                onAddBookmark = { vm.addBookmark(vm.currentExcerpt()) },
                onAddNote = { showNoteEditor = true }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 88.dp)
        )

        // 朗读控制条（贴底显示，覆盖正文但避开悬浮球区域）
        if (showTts) {
            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                com.latiao.reader.ui.common.TtsBar(
                    player = app.tts,
                    onDismiss = { showTts = false },
                    voiceId = prefs.ttsVoiceId,
                    moodKey = prefs.ttsMood,
                    onVoiceChange = { id -> scope.launch { app.settings.setTtsVoice(id) } },
                    onMoodChange = { key -> scope.launch { app.settings.setTtsMood(key) } }
                )
            }
        }

        // 单手操作悬浮球：把全部功能收拢到下半屏的左下或右下
        if (book != null && prefs.floatingBall) {
            FloatingBallMenu(
                prefs = prefs,
                settings = app.settings,
                chapterTitle = if (book.type == BookType.PDF) "第 ${vm.currentLocator().pageIndex + 1} 页"
                else state.chapterTitle,
                ratio = vm.currentLocator().ratio,
                onRatioChange = onRatioChange,
                isPdf = book.type == BookType.PDF,
                chapterCount = state.chapterCount,
                onOpenToc = { showToc = true },
                onPrevChapter = vm::prevChapter,
                onNextChapter = vm::nextChapter,
                onAddBookmark = { vm.addBookmark(vm.currentExcerpt()) },
                onAddNote = { showNoteEditor = true },
                onOpenBookmarks = onOpenBookmarks,
                onOpenNotes = onOpenNotes,
                onOpenShelf = onOpenShelf,
                onOpenSettings = { showSettings = true },
                onBack = onBack
            )
        }
    }

    if (showToc) {
        TocSheet(
            toc = state.toc,
            chapterCount = state.chapterCount,
            pageCount = pdfPageCount,
            bookType = book?.type,
            currentChapter = vm.currentLocator().chapterIndex,
            currentPage = vm.currentLocator().pageIndex,
            onSelect = { entry -> vm.jumpTo(entry) },
            onJumpPage = { page -> vm.jumpToPage(page) },
            onDismiss = { showToc = false }
        )
    }

    if (showSettings) {
        // v3.3：阅读设置改为全屏覆盖页（不是底部弹层）；关闭后回到原阅读位置
        Dialog(
            onDismissRequest = { showSettings = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(Modifier.fillMaxSize().background(palette.background)) {
                SettingsPage(settings = app.settings, modifier = Modifier.fillMaxSize())
            }
        }
    }

    if (showNoteEditor) {
        NoteEditorDialog(
            quote = vm.currentExcerpt(),
            onDismiss = { showNoteEditor = false },
            onSave = { quote, content ->
                vm.addNote(quote, content)
                showNoteEditor = false
            }
        )
    }
}

/**
 * 翻页手势：
 * 1. 左右滑动翻页（SWIPE / BOTH）
 * 2. 点击屏幕右半部分下一页、左半部分上一页（TAP / BOTH；中间 10% 留给工具栏开关）
 * 3. 上下拖动不拦截，交给 LazyColumn 原生滚动
 */
private fun Modifier.readerPagingGestures(
    pageMode: PageMode,
    onPage: (Int) -> Unit,
    onTapCenter: () -> Unit
): Modifier = this.pointerInput(pageMode) {
    val swipePx = 42.dp.toPx()
    val tapSlopPx = 12.dp.toPx()

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val start = down.position
        val startAt = System.currentTimeMillis()
        var dx = 0f
        var dy = 0f
        var swiping = false
        var consumedByOther = false

        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            dx = change.position.x - start.x
            dy = change.position.y - start.y

            val canSwipe = pageMode == PageMode.SWIPE || pageMode == PageMode.BOTH
            if (canSwipe && !swiping && abs(dx) > swipePx && abs(dx) > abs(dy) * 1.3f) {
                swiping = true
            }
            if (swiping) change.consume()

            if (!change.pressed) {
                if (!swiping && change.isConsumed) consumedByOther = true
                break
            }
        }

        val dist = sqrt(dx * dx + dy * dy)
        val elapsed = System.currentTimeMillis() - startAt

        when {
            swiping -> onPage(if (dx < 0) 1 else -1)
            // 位移很小且很快抬起 —— 点击；慢按（长按选词）不处理，留给选区
            !consumedByOther && dist <= tapSlopPx && elapsed <= 350 -> {
                val w = size.width.toFloat()
                val tapPaging = pageMode == PageMode.TAP || pageMode == PageMode.BOTH
                if (tapPaging) {
                    when {
                        start.x < w * 0.45f -> onPage(-1)
                        start.x > w * 0.55f -> onPage(1)
                        else -> onTapCenter()
                    }
                } else {
                    onTapCenter()
                }
            }
        }
    }
}

@Composable
private fun TextReaderContent(
    flat: List<FlatBlock>,
    book: com.latiao.reader.model.Book?,
    listState: LazyListState,
    palette: ReaderPalette,
    prefs: ReaderPrefs,
    ttsTargetKey: String? = null,
    ttsSentence: String = ""
) {
    val fontFamily = fontFamilyOf(prefs.font)
    val ttsHighlightColor = palette.highlight.copy(alpha = if (palette.isDark) 0.42f else 0.65f)

    /** 给当前朗读句加底色：保留原有 annotated 样式，只叠加背景 */
    fun withTtsHighlight(base: AnnotatedString, key: String): AnnotatedString {
        if (ttsTargetKey != key || ttsSentence.isBlank()) return base
        val needle = ttsSentence.trim().take(12)
        val start = base.text.indexOf(needle)
        if (start < 0) return base
        val end = (start + ttsSentence.length).coerceAtMost(base.text.length)
        return buildAnnotatedString {
            append(base)
            addStyle(SpanStyle(background = ttsHighlightColor), start, end)
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = 56.dp,
            bottom = 72.dp
        )
    ) {
        items(flat, key = { it.key }) { item ->
            when (val block = item.block) {
                is Block.Text -> {
                    when (block.kind) {
                        com.latiao.reader.model.TextKind.DIVIDER -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 14.dp)
                                    .height(1.dp)
                                    .background(palette.muted.copy(alpha = 0.35f))
                            )
                        }
                        com.latiao.reader.model.TextKind.CODE -> {
                            Text(
                                text = block.text,
                                color = palette.codeText,
                                fontSize = (prefs.fontSize - 1f).coerceAtLeast(11f).sp,
                                lineHeight = (prefs.fontSize * 1.35f).sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(palette.codeBg)
                                    .padding(10.dp)
                            )
                        }
                        else -> {
                            val isTitle = block.kind == com.latiao.reader.model.TextKind.TITLE
                            val isSub = block.kind == com.latiao.reader.model.TextKind.SUBTITLE
                            val isQuote = block.kind == com.latiao.reader.model.TextKind.QUOTE
                            val isList = block.kind == com.latiao.reader.model.TextKind.LIST
                            val fontSizeSp = when {
                                isTitle -> prefs.fontSize + 4
                                isSub -> prefs.fontSize + 2
                                else -> prefs.fontSize
                            }.sp
                            val rowBg = if (ttsTargetKey == item.key) Modifier.background(
                                palette.highlight.copy(alpha = if (palette.isDark) 0.16f else 0.22f),
                                RoundedCornerShape(4.dp)
                            ) else Modifier
                            Row(
                                modifier = Modifier.fillMaxWidth().then(rowBg)
                            ) {
                                if (isQuote) {
                                    Box(
                                        modifier = Modifier
                                            .padding(end = 10.dp)
                                            .width(3.dp)
                                            .height((prefs.fontSize * prefs.lineSpacing * 1.2f).dp)
                                            .background(palette.muted.copy(alpha = 0.5f))
                                    )
                                }
                                val baseText = block.annotated ?: AnnotatedString(block.text)
                                Text(
                                    text = withTtsHighlight(baseText, item.key),
                                    color = when {
                                        isTitle || isSub -> palette.title
                                        isQuote -> palette.muted
                                        else -> palette.text
                                    },
                                    fontSize = fontSizeSp,
                                    lineHeight = (prefs.fontSize * prefs.lineSpacing).sp,
                                    fontFamily = fontFamily,
                                    textAlign = if (isList || isQuote) TextAlign.Start else TextAlign.Justify,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(
                                            start = ((if (isList) 12 + block.indent * 16 else block.indent * 14)).dp,
                                            top = if (isTitle) 20.dp else if (isSub) 14.dp else 6.dp,
                                            bottom = if (isTitle) 12.dp else if (isSub) 8.dp else 6.dp
                                        )
                                )
                            }
                        }
                    }
                }
                is Block.Image -> {
                    if (book != null) {
                        if (block.filePath != null) {
                            MdImage(
                                filePath = block.filePath,
                                alt = block.alt,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp)
                            )
                        } else {
                            EpubImage(
                                book = book,
                                zipPath = block.zipPath,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderTopBar(
    title: String,
    subtitle: String,
    palette: ReaderPalette,
    onBack: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenShelf: () -> Unit,
    onOpenSettings: () -> Unit,
    onReadAloud: () -> Unit,
    menuExpanded: Boolean,
    onMenuToggle: (Boolean) -> Unit
) {
    Surface(
        color = palette.background.copy(alpha = 0.96f),
        shadowElevation = 3.dp,
        contentColor = palette.text
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PressIconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回", tint = palette.text)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    color = palette.text
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        color = palette.muted
                    )
                }
            }
            PressIconButton(onClick = onReadAloud) {
                Icon(Icons.Default.VolumeUp, contentDescription = "朗读", tint = palette.text)
            }
            PressIconButton(onClick = onOpenBookmarks) {
                Icon(Icons.Default.BookmarkAdd, contentDescription = "书签", tint = palette.text)
            }
            PressIconButton(onClick = onOpenNotes) {
                Icon(Icons.Default.EditNote, contentDescription = "笔记", tint = palette.text)
            }
            Box {
                PressIconButton(onClick = { onMenuToggle(true) }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多", tint = palette.text)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { onMenuToggle(false) }) {
                    DropdownMenuItem(text = { Text("书签列表") }, onClick = { onMenuToggle(false); onOpenBookmarks() })
                    DropdownMenuItem(text = { Text("笔记列表") }, onClick = { onMenuToggle(false); onOpenNotes() })
                    DropdownMenuItem(text = { Text("回到书架") }, onClick = { onMenuToggle(false); onOpenShelf() })
                    DropdownMenuItem(text = { Text("阅读设置") }, onClick = { onMenuToggle(false); onOpenSettings() })
                }
            }
        }
    }
}

@Composable
private fun ReaderBottomBar(
    palette: ReaderPalette,
    ratio: Float,
    isPdf: Boolean,
    chapterCount: Int,
    onRatioChange: (Float) -> Unit,
    onOpenToc: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onOpenSettings: () -> Unit,
    onAddBookmark: () -> Unit,
    onAddNote: () -> Unit
) {
    var sliderValue by remember(ratio) { mutableStateOf(ratio.coerceIn(0f, 1f)) }
    Surface(
        color = palette.background.copy(alpha = 0.96f),
        shadowElevation = 3.dp,
        contentColor = palette.text
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${(sliderValue * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.muted,
                    modifier = Modifier.width(40.dp)
                )
                Slider(
                    value = sliderValue,
                    onValueChange = { sliderValue = it },
                    onValueChangeFinished = { onRatioChange(sliderValue) },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                PressIconButton(onClick = onOpenToc) {
                    Icon(Icons.Default.List, contentDescription = "目录", tint = palette.text)
                }
                if (!isPdf && chapterCount > 1) {
                    PressIconButton(onClick = onPrev) {
                        Icon(Icons.Default.NavigateBefore, contentDescription = "上一章", tint = palette.text)
                    }
                    PressIconButton(onClick = onNext) {
                        Icon(Icons.Default.NavigateNext, contentDescription = "下一章", tint = palette.text)
                    }
                }
                PressIconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.FormatSize, contentDescription = "字号与主题", tint = palette.text)
                }
                PressIconButton(onClick = onAddBookmark) {
                    Icon(Icons.Default.BookmarkAdd, contentDescription = "加书签", tint = palette.text)
                }
                PressIconButton(onClick = onAddNote) {
                    Icon(Icons.Default.EditNote, contentDescription = "写笔记", tint = palette.text)
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
