package com.latiao.reader.ui.rss

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.latiao.reader.data.collections.CollectionItem
import com.latiao.reader.data.rss.RssArticle
import com.latiao.reader.data.rss.RssFeed
import com.latiao.reader.ui.common.CollectionEditDialog
import com.latiao.reader.ui.common.CollectionSwatch
import com.latiao.reader.ui.common.FlipTile
import com.latiao.reader.ui.common.RemoteImage
import com.latiao.reader.ui.common.tileScrim
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroChip
import com.latiao.reader.ui.theme.MetroPageHeader
import com.latiao.reader.ui.theme.MetroPalette
import com.latiao.reader.ui.theme.MetroPivotHeader
import com.latiao.reader.ui.theme.MetroSquareButton
import com.latiao.reader.ui.theme.PressIconButton
import com.latiao.reader.ui.theme.PressTextButton
import com.latiao.reader.ui.common.MetroCmd
import com.latiao.reader.ui.common.MetroPageBar
import com.latiao.reader.ui.common.MetroStatusMessage
import com.latiao.reader.ui.theme.bouncyClickable
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RssListScreen(
    vm: RssViewModel,
    onOpenArticle: (Long) -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenManager: () -> Unit = {}
) {
    val feeds by vm.feeds.collectAsState()
    val articles by vm.articles.collectAsState()
    val selected by vm.selectedFeedId.collectAsState()
    val categories by vm.categories.collectAsState()
    val selectedCategory by vm.selectedCategory.collectAsState()
    val recommendedOnly by vm.recommendedOnly.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val ui by vm.ui.collectAsState()
    val c = LocalMetroColors.current
    var localToast by remember { mutableStateOf<String?>(null) }

    // 自动刷新：进入 RSS 页、以及从后台回到前台时各判定一次（静默、内部去重）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.maybeAutoRefresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(vm) { vm.maybeAutoRefresh() }

    val feedTitleOf: (Long) -> String = { id -> feeds.firstOrNull { it.id == id }?.title ?: "RSS" }
    val categoryOf: (Long) -> String = { id -> feeds.firstOrNull { it.id == id }?.category ?: "未分类" }
    val categoryColorOf: (Long) -> Color = { id ->
        val f = feeds.firstOrNull { it.id == id }
        val hex = f?.color.orEmpty()
        if (hex.isNotBlank()) MetroPalette.parseHex(hex) else MetroPalette.forCategory(f?.category ?: "未分类")
    }
    val recommendedOf: (Long) -> Boolean = { id -> feeds.firstOrNull { it.id == id }?.recommended == true }
    val selectedCategoryItem = categories.firstOrNull { it.id == selectedCategory }
    val selectedCategoryName = selectedCategoryItem?.name
    val selectedFeedName = feeds.firstOrNull { it.id == selected }?.title
    val defaultView = selectedCategory == null && !recommendedOnly && selected == 0L
    val heads = remember(articles) { articles.take(5) }
    val rest = remember(articles) { if (articles.size > 5) articles.drop(5) else emptyList() }
    val visibleFeeds = if (selectedCategory == null) feeds else feeds.filter { selectedCategory in it.collectionIds }
    val unreadByFeed = remember(articles) {
        articles.filter { !it.read }.groupingBy { it.feedId }.eachCount()
    }

    val metaText = when {
        recommendedOnly -> "★ 推荐 · ${articles.size} 篇"
        selectedFeedName != null -> "$selectedFeedName · ${articles.size} 篇"
        selectedCategoryName != null -> "$selectedCategoryName · ${articles.size} 篇"
        else -> "今日头条 · ${articles.size} 篇"
    }

    Box(Modifier.fillMaxSize().background(c.background)) {
        Column(Modifier.fillMaxSize()) {
            MetroPageBar(
                meta = if (ui.refreshing) "正在刷新 · ${ui.refreshProgress.ifBlank { "…" }}" else metaText,
                primary = listOf(
                    MetroCmd(Icons.Default.Refresh, "刷新") { vm.refresh() },
                    MetroCmd(Icons.Default.Menu, "管理") { onOpenManager() }
                ),
                more = listOf(
                    MetroCmd(Icons.Default.Add, "添加订阅源") { onOpenManager() },
                    MetroCmd(Icons.Default.Translate, "翻译当前文章") { localToast = "请先打开一篇文章，再在文章页翻译" }
                )
            )

            // 第一排：分类 —— 一行文字（选中白 / 粗，未选灰），不再是两排小方块
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PivotTextChip("全部", selectedCategory == null && !recommendedOnly && selected == 0L) {
                    vm.selectCategory(null)
                    vm.selectFeed(0L)
                    if (recommendedOnly) vm.toggleRecommendedOnly()
                }
                PivotTextChip("★ 推荐", recommendedOnly) { vm.toggleRecommendedOnly() }
                categories.forEach { cat ->
                    PivotTextChip(cat.name, selectedCategory == cat.id) {
                        vm.selectCategory(if (selectedCategory == cat.id) null else cat.id)
                    }
                }
            }

            if (selectedCategoryName != null) {
                val note = selectedCategoryItem?.note.orEmpty()
                Text(
                    listOf(selectedCategoryName, note).filter { it.isNotBlank() }.joinToString("  ·  "),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            if (ui.refreshing) {
                Box(Modifier.fillMaxWidth().height(2.dp).background(c.accent))
                Text(
                    ui.refreshProgress,
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            if (articles.isEmpty() && !ui.refreshing) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val tip = when {
                            feeds.isEmpty() -> "还没有订阅源"
                            recommendedOnly -> "还没有标为 ★ 推荐的订阅源"
                            selectedCategoryName != null -> "「$selectedCategoryName」下还没有文章"
                            else -> "这个源还没有文章"
                        }
                        Text(tip, style = MaterialTheme.typography.titleMedium, color = c.text)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (feeds.isEmpty()) "点上方「管理」→ 添加订阅源，填 RSS 地址"
                            else "点上方「刷新」拉取最新文章",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                    }
                }
                return@Column
            }

            if (defaultView) {
                // ---------------- 默认视图：今日头条 + 订阅源磁贴 + 最新更新 ----------------
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "today-line") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                            Text("今日头条", color = c.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text(
                                "更新于刚刚 · 共 ${articles.size} 篇",
                                color = c.muted,
                                fontSize = 11.sp
                            )
                        }
                    }
                    item(key = "headline") {
                        HeadlineFlipTile(
                            heads = heads,
                            live = prefs.liveTiles,
                            feedTitleOf = feedTitleOf,
                            categoryOf = categoryOf,
                            categoryColorOf = categoryColorOf,
                            recommendedOf = recommendedOf,
                            onOpen = { a -> vm.markRead(a.id); onOpenArticle(a.id) }
                        )
                    }
                    if (visibleFeeds.isNotEmpty()) {
                        item(key = "source-head") {
                            RssSectionHead("订阅源", "左右滑动 · 点开只看这个源")
                        }
                        item(key = "source-row") {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(visibleFeeds, key = { it.id }) { f ->
                                    val latest = remember(articles, f.id) {
                                        articles.firstOrNull { it.feedId == f.id && it.imageUrl.isNotBlank() }
                                            ?: articles.firstOrNull { it.feedId == f.id }
                                    }
                                    SourceTile(
                                        feed = f,
                                        latest = latest,
                                        unread = unreadByFeed[f.id] ?: 0,
                                        onClick = { vm.selectFeed(f.id) }
                                    )
                                }
                            }
                        }
                    }
                    if (rest.isNotEmpty()) {
                        item(key = "latest-head") {
                            RssSectionHead("最新更新", "全部 ${rest.size} 条 · 按时间排序")
                        }
                        items(rest, key = { "rest-${it.id}" }) { a ->
                            ArticleWideTile(
                                article = a,
                                feedTitle = feedTitleOf(a.feedId),
                                category = categoryOf(a.feedId),
                                categoryColor = categoryColorOf(a.feedId),
                                recommended = recommendedOf(a.feedId),
                                onClick = { vm.markRead(a.id); onOpenArticle(a.id) }
                            )
                        }
                    }
                }
            } else {
                // ---------------- 筛选视图：按时间排列的头图磁贴 ----------------
                val title = when {
                    recommendedOnly -> "★ 推荐源"
                    selectedFeedName != null -> selectedFeedName
                    selectedCategoryName != null -> selectedCategoryName
                    else -> "全部文章"
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item(key = "filter-head") {
                        RssSectionHead(title, "共 ${articles.size} 篇 · 按时间排序")
                    }
                    items(articles, key = { it.id }) { a ->
                        ArticleWideTile(
                            article = a,
                            feedTitle = feedTitleOf(a.feedId),
                            category = categoryOf(a.feedId),
                            categoryColor = categoryColorOf(a.feedId),
                            recommended = recommendedOf(a.feedId),
                            onClick = { vm.markRead(a.id); onOpenArticle(a.id) }
                        )
                    }
                }
            }
        }

        // 平色状态条（替代 Snackbar）
        MetroStatusMessage(
            text = ui.toast ?: localToast,
            onConsume = {
                if (ui.toast != null) vm.consumeToast() else localToast = null
            },
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
        )
    }
}

/** 订阅与分类管理：全屏二级页（右侧滑入、返回滑出），不再用 ModalBottomSheet */
@Composable
fun RssManagerScreen(vm: RssViewModel, onBack: () -> Unit) {
    val feeds by vm.feeds.collectAsState()
    val categories by vm.categories.collectAsState()
    val c = LocalMetroColors.current
    BackHandler { onBack() }
    Column(Modifier.fillMaxSize().background(c.background).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).bouncyClickable(scaleDown = 0.94f, onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = c.text)
            }
            Text("订阅与分类管理", color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        }
        FeedManager(vm = vm, feeds = feeds, categories = categories)
    }
}

/** WP10 Pivot 风格文字筛选：选中白色中等字重，未选灰色细体；不再用方块 chip */
@Composable
private fun PivotTextChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalMetroColors.current
    Text(
        text,
        color = if (selected) c.text else c.muted,
        fontSize = 19.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier
            .bouncyClickable(onClick = onClick)
            .padding(vertical = 5.dp)
    )
}

@Composable
private fun FeedTextChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalMetroColors.current
    Text(
        text,
        color = if (selected) c.text else c.muted,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .bouncyClickable(onClick = onClick)
            .padding(vertical = 3.dp)
    )
}

@Composable
private fun RssSectionHead(title: String, trailing: String) {
    val c = LocalMetroColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Text(
            title,
            color = c.text,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f)
        )
        Text(trailing, color = c.muted, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 今日头条：5 条头条轮播的大图磁贴（8 秒一条，3D 翻面；点开当前那一条） */
@Composable
private fun HeadlineFlipTile(
    heads: List<RssArticle>,
    live: Boolean,
    feedTitleOf: (Long) -> String,
    categoryOf: (Long) -> String,
    categoryColorOf: (Long) -> Color,
    recommendedOf: (Long) -> Boolean,
    onOpen: (RssArticle) -> Unit
) {
    if (heads.isEmpty()) return
    FlipTile(
        pages = heads.size,
        key = heads.joinToString(",") { it.id.toString() },
        enabled = live,
        intervalMs = 8000L,
        startDelayMs = 3200L,
        modifier = Modifier.fillMaxWidth().height(212.dp),
        onClick = { idx -> heads.getOrNull(idx)?.let { onOpen(it) } }
    ) { idx ->
        val a = heads.getOrNull(idx) ?: return@FlipTile
        val category = categoryOf(a.feedId)
        Box(Modifier.fillMaxSize().background(categoryColorOf(a.feedId))) {
            RemoteImage(
                url = a.imageUrl,
                placeholderColor = categoryColorOf(a.feedId),
                placeholderLabel = "",
                modifier = Modifier.fillMaxSize(),
                contentDescription = a.title
            )
            Box(Modifier.fillMaxSize().background(tileScrim()))
            Row(
                modifier = Modifier.align(Alignment.TopStart).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    (if (recommendedOf(a.feedId)) "★ " else "") + category,
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp
                )
                if (a.translatedText.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text("译", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
            Column(
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
            ) {
                Text(
                    a.title,
                    color = Color.White,
                    fontSize = 24.sp,
                    lineHeight = 31.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    listOf(feedTitleOf(a.feedId), formatTime(a.publishedAt)).filter { it.isNotBlank() }.joinToString("  ·  "),
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                "${idx + 1} / ${heads.size}",
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 11.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp)
            )
        }
    }
}

/** 订阅源横向磁贴：最新文章头图 + 源名 + 未读徽标，点开只看这个源 */
@Composable
private fun SourceTile(feed: RssFeed, latest: RssArticle?, unread: Int, onClick: () -> Unit) {
    val color = MetroPalette.parseHex(feed.color)
    Box(
        modifier = Modifier
            .width(150.dp)
            .height(114.dp)
            .background(color)
            .bouncyClickable(onClick = onClick)
    ) {
        if (latest != null) {
            RemoteImage(
                url = latest.imageUrl,
                placeholderColor = color,
                placeholderLabel = "",
                modifier = Modifier.fillMaxSize(),
                contentDescription = feed.title
            )
            Box(Modifier.fillMaxSize().background(tileScrim()))
        }
        Text(
            feed.title,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 9.dp, end = 34.dp)
        )
        if (unread > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .background(Color(0xAA000000), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (unread > 99) "99+" else "$unread",
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        if (latest != null) {
            Text(
                latest.title,
                color = Color.White,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, bottom = 9.dp)
            )
        }
    }
}

/** 信息流磁贴：头图满铺 + 深色渐变 + 白字（无图时退回分类色块） */
@Composable
private fun ArticleWideTile(
    article: RssArticle,
    feedTitle: String,
    category: String,
    categoryColor: Color,
    recommended: Boolean,
    onClick: () -> Unit
) {
    val c = LocalMetroColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(132.dp)
            .alpha(if (article.read) 0.66f else 1f)
            .background(categoryColor)
            .bouncyClickable(onClick = onClick)
    ) {
        RemoteImage(
            url = article.imageUrl,
            placeholderColor = categoryColor,
            placeholderLabel = "",
            modifier = Modifier.fillMaxSize(),
            contentDescription = article.title
        )
        Box(Modifier.fillMaxSize().background(tileScrim()))
        Text(
            (if (recommended) "★ " else "") + category,
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.sp,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 10.dp)
        )
        if (article.translatedText.isNotBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .background(c.accent)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text("译", color = c.onAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
        Column(
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = 11.dp)
        ) {
            Text(
                article.title,
                color = Color.White,
                fontSize = 18.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                listOf(feedTitle, formatTime(article.publishedAt)).filter { it.isNotBlank() }.joinToString("  ·  "),
                color = Color.White.copy(alpha = 0.86f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private data class CollectionTarget(val existing: CollectionItem?)

/**
 * 订阅与分类管理（v3 方案 A：就地操作）
 * - 常态：列表项只展示信息 + ★推荐；删除等破坏性操作收在「⋯」菜单里并二次确认；
 * - 点顶部「编辑」进入编辑态：分类行出现拖拽手柄（排序），可拖动调整顺序；
 * - 新建分类 / 添加订阅源用明确文字按钮；表单全部走应用内对话框。
 */
@Composable
private fun FeedManager(
    vm: RssViewModel,
    feeds: List<RssFeed>,
    categories: List<CollectionItem>
) {
    val c = LocalMetroColors.current
    var editMode by remember { mutableStateOf(false) }
    var tip by remember { mutableStateOf<String?>(null) }
    var showAddFeed by remember { mutableStateOf(false) }
    var collectionDialog by remember { mutableStateOf<CollectionTarget?>(null) }
    var renameFeedTarget by remember { mutableStateOf<RssFeed?>(null) }
    var deleteFeedTarget by remember { mutableStateOf<RssFeed?>(null) }
    var pickFeedTarget by remember { mutableStateOf<RssFeed?>(null) }
    var renameColTarget by remember { mutableStateOf<CollectionItem?>(null) }
    var deleteColTarget by remember { mutableStateOf<CollectionItem?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 28.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("订阅与分类管理", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            PressTextButton(onClick = { editMode = !editMode }) { Text(if (editMode) "完成" else "编辑") }
        }
        Text(
            if (editMode) "拖动分类左侧的 ≡ 可以调整顺序；点「⋯」可编辑资料、改名或删除分类。"
            else "所有分类都可编辑资料（封面 / 简介 / 色块）、改名和删除；一个订阅源可同时属于多个分类。点「编辑」可调整分类顺序。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // ---------------- 分类 ----------------
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("分类", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            PressTextButton(onClick = { collectionDialog = CollectionTarget(null) }) { Text("＋ 新建分类") }
        }
        if (categories.isEmpty()) {
            Text(
                "还没有分类。点「＋ 新建分类」创建；订阅源仍可先放在「未分类」。",
                style = MaterialTheme.typography.bodySmall,
                color = c.muted
            )
        }
        categories.forEach { col ->
            key(col.id) {
                CategoryManagerRow(
                    item = col,
                    count = feeds.count { col.id in it.collectionIds },
                    index = categories.indexOf(col),
                    total = categories.size,
                    editMode = editMode,
                    onMove = { dir -> vm.moveCollection(col.id, dir) },
                    onEdit = { collectionDialog = CollectionTarget(col) },
                    onRename = { renameColTarget = col },
                    onDelete = { deleteColTarget = col }
                )
            }
        }

        // ---------------- 订阅源 ----------------
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("订阅源", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            PressTextButton(onClick = { showAddFeed = true }) { Text("＋ 添加订阅源") }
        }
        if (feeds.isEmpty()) {
            Text(
                "还没有订阅源，点「＋ 添加订阅源」填 RSS 地址。",
                style = MaterialTheme.typography.bodySmall,
                color = c.muted
            )
        }
        feeds.forEach { f ->
            var menu by remember(f.id) { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val catNames = categories.filter { it.id in f.collectionIds }.map { it.name }
                Column(modifier = Modifier.weight(1f)) {
                    Text(f.title, style = MaterialTheme.typography.bodyMedium, color = c.text)
                    Text(
                        f.url, style = MaterialTheme.typography.labelSmall, color = c.muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (catNames.isEmpty()) "未分类" else catNames.joinToString("  ·  "),
                        style = MaterialTheme.typography.labelSmall, color = c.accent,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    if (f.lastError.isNotBlank()) {
                        Text(
                            f.lastError, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                // ★ 推荐保留原位
                PressIconButton(onClick = { vm.setFeedRecommended(f.id, !f.recommended) }) {
                    Text(
                        if (f.recommended) "★" else "☆",
                        color = if (f.recommended) Color(0xFFF0A30A) else c.muted,
                        fontSize = 18.sp
                    )
                }
                // 其余操作（重命名 / 所属分类 / 启停 / 删除）收进「⋯」
                Box {
                    PressIconButton(onClick = { menu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "更多操作", tint = c.muted)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("重命名") },
                            onClick = { menu = false; renameFeedTarget = f }
                        )
                        DropdownMenuItem(
                            text = { Text("所属分类…") },
                            onClick = { menu = false; pickFeedTarget = f }
                        )
                        DropdownMenuItem(
                            text = { Text(if (f.enabled) "停用这个源" else "启用这个源") },
                            onClick = { menu = false; vm.setFeedEnabled(f.id, !f.enabled) }
                        )
                        DropdownMenuItem(
                            text = { Text("删除订阅源", color = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; deleteFeedTarget = f }
                        )
                    }
                }
            }
        }

        tip?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = c.accent)
        }
    }

    // ---------------- 对话框们 ----------------
    if (showAddFeed) {
        AddFeedDialog(
            categories = categories,
            onDismiss = { showAddFeed = false },
            onAdd = { title, url, ids, cb ->
                vm.addFeed(title, url, ids) { ok, msg ->
                    cb(ok, msg)
                    tip = msg
                    if (ok) showAddFeed = false
                }
            }
        )
    }

    collectionDialog?.let { target ->
        val existing = target.existing
        CollectionEditDialog(
            title = if (existing == null) "新建分类" else "编辑分类",
            initial = existing,
            onDismiss = { collectionDialog = null },
            onSave = { name, note, cover, color ->
                if (existing == null) {
                    vm.addCollection(name, note, cover, color)
                } else {
                    vm.updateCollection(existing.id, name, note, cover, color)
                }
                collectionDialog = null
            }
        )
    }

    renameColTarget?.let { col ->
        var value by remember(col.id) { mutableStateOf(col.name) }
        AlertDialog(
            onDismissRequest = { renameColTarget = null },
            title = { Text("重命名分类") },
            text = {
                OutlinedTextField(
                    value = value, onValueChange = { value = it },
                    singleLine = true, label = { Text("新名称") }
                )
            },
            confirmButton = {
                PressTextButton(onClick = {
                    if (value.isNotBlank()) vm.renameCollection(col.id, value)
                    renameColTarget = null
                }) { Text("确定") }
            },
            dismissButton = { PressTextButton(onClick = { renameColTarget = null }) { Text("取消") } }
        )
    }

    deleteColTarget?.let { col ->
        AlertDialog(
            onDismissRequest = { deleteColTarget = null },
            title = { Text("删除分类") },
            text = { Text("删除「${col.name}」？订阅源不会被删除；如果它还属于其他分类会继续保留，否则退回「未分类」。") },
            confirmButton = {
                PressTextButton(onClick = {
                    vm.removeCollection(col.id)
                    deleteColTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { PressTextButton(onClick = { deleteColTarget = null }) { Text("取消") } }
        )
    }

    renameFeedTarget?.let { feed ->
        var value by remember(feed.id) { mutableStateOf(feed.title) }
        AlertDialog(
            onDismissRequest = { renameFeedTarget = null },
            title = { Text("重命名订阅源") },
            text = {
                OutlinedTextField(
                    value = value, onValueChange = { value = it },
                    singleLine = true, label = { Text("名称") }
                )
            },
            confirmButton = {
                PressTextButton(onClick = {
                    if (value.isNotBlank()) vm.renameFeed(feed.id, value)
                    renameFeedTarget = null
                }) { Text("确定") }
            },
            dismissButton = { PressTextButton(onClick = { renameFeedTarget = null }) { Text("取消") } }
        )
    }

    deleteFeedTarget?.let { feed ->
        AlertDialog(
            onDismissRequest = { deleteFeedTarget = null },
            title = { Text("删除订阅源") },
            text = { Text("删除「${feed.title}」及其所有文章？此操作不可撤销。") },
            confirmButton = {
                PressTextButton(onClick = {
                    vm.deleteFeed(feed.id)
                    deleteFeedTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { PressTextButton(onClick = { deleteFeedTarget = null }) { Text("取消") } }
        )
    }

    pickFeedTarget?.let { picked ->
        val fresh = feeds.firstOrNull { it.id == picked.id } ?: picked
        AlertDialog(
            onDismissRequest = { pickFeedTarget = null },
            title = { Text("所属分类", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        fresh.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    if (categories.isEmpty()) {
                        Text("还没有分类，可在管理页新建。", style = MaterialTheme.typography.bodySmall, color = c.muted)
                    }
                    categories.forEach { col ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .bouncyClickable { vm.toggleFeedCollection(fresh.id, col.id) }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = col.id in fresh.collectionIds,
                                onCheckedChange = { vm.toggleFeedCollection(fresh.id, col.id) }
                            )
                            CollectionSwatch(col, 22.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(col.name, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "可多选：一个订阅源可以同时属于多个分类。",
                        style = MaterialTheme.typography.labelSmall, color = c.muted
                    )
                }
            },
            confirmButton = {
                PressTextButton(onClick = { pickFeedTarget = null }) { Text("完成") }
            }
        )
    }
}

/** 管理列表里的分类行：常态只展示；编辑态左侧出现 ≡ 拖拽手柄，右侧 ⋯ 菜单 */
@Composable
private fun CategoryManagerRow(
    item: CollectionItem,
    count: Int,
    index: Int,
    total: Int,
    editMode: Boolean,
    onMove: (Int) -> Boolean,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val c = LocalMetroColors.current
    val density = LocalDensity.current
    val step = with(density) { 56.dp.toPx() }
    var dragDy by remember(item.id) { mutableStateOf(0f) }
    var menu by remember(item.id) { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (editMode) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .pointerInput(item.id) {
                        detectDragGestures(
                            onDragStart = { dragDy = 0f },
                            onDrag = { change, drag ->
                                change.consume()
                                dragDy += drag.y
                                if (dragDy > step * 0.7f) {
                                    if (onMove(1)) dragDy -= step else dragDy = 0f
                                } else if (dragDy < -step * 0.7f) {
                                    if (onMove(-1)) dragDy += step else dragDy = 0f
                                }
                            },
                            onDragEnd = { dragDy = 0f },
                            onDragCancel = { dragDy = 0f }
                        )
                    },
                contentAlignment = Alignment.Center
            ) { Text("≡", fontSize = 20.sp, color = c.muted) }
        }
        CollectionSwatch(item, 30.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.bodyMedium, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOf(
                item.note.takeIf { it.isNotBlank() }.orEmpty(),
                "$count 个源"
            ).filter { it.isNotBlank() }.joinToString("  ·  ")
            Text(sub, style = MaterialTheme.typography.labelSmall, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (editMode) {
            Box {
                PressIconButton(onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "分类操作", tint = c.muted)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("编辑资料（封面 / 简介 / 色块）") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(
                        text = { Text("上移", color = if (index <= 0) c.muted else c.text) },
                        enabled = index > 0,
                        onClick = { menu = false; onMove(-1) }
                    )
                    DropdownMenuItem(
                        text = { Text("下移", color = if (index >= total - 1) c.muted else c.text) },
                        enabled = index < total - 1,
                        onClick = { menu = false; onMove(1) }
                    )
                    DropdownMenuItem(
                        text = { Text("删除分类", color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; onDelete() }
                    )
                }
            }
        }
    }
}

/** 添加订阅源：名称 / 地址 / 多选分类（应用内对话框） */
@Composable
private fun AddFeedDialog(
    categories: List<CollectionItem>,
    onDismiss: () -> Unit,
    onAdd: (String, String, List<String>, (Boolean, String) -> Unit) -> Unit
) {
    val c = LocalMetroColors.current
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加订阅源") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = title, onValueChange = { title = it },
                    label = { Text("名称（可选）") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url, onValueChange = { url = it },
                    label = { Text("RSS 地址") }, singleLine = true,
                    placeholder = { Text("https://example.com/feed.xml") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                Text("归入分类（可多选，留空即未分类）", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                if (categories.isEmpty()) {
                    Text("还没有分类，添加后可在管理页新建分类并归类。", style = MaterialTheme.typography.labelSmall, color = c.muted)
                }
                categories.forEach { col ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .bouncyClickable {
                                selected = if (col.id in selected) selected - col.id else selected + col.id
                            }
                            .padding(vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = col.id in selected,
                            onCheckedChange = { on ->
                                selected = if (on) selected + col.id else selected - col.id
                            }
                        )
                        CollectionSwatch(col, 22.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(col.name, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            PressTextButton(onClick = {
                if (url.isBlank()) { error = "请填写 RSS 地址"; return@PressTextButton }
                onAdd(title, url, selected.toList()) { ok, msg ->
                    if (ok) onDismiss() else error = msg
                }
            }) { Text("添加并抓取") }
        },
        dismissButton = { PressTextButton(onClick = onDismiss) { Text("取消") } }
    )
}

private fun formatTime(ts: Long): String {
    if (ts <= 0L) return ""
    val locale = Locale.getDefault()
    val date = java.util.Date(ts)
    val today = java.text.SimpleDateFormat("yyyyMMdd", locale).format(java.util.Date())
    val day = java.text.SimpleDateFormat("yyyyMMdd", locale).format(date)
    val pattern = if (today == day) "HH:mm" else "MM-dd HH:mm"
    return java.text.SimpleDateFormat(pattern, locale).format(date)
}
