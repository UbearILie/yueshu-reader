package com.latiao.reader.ui.rss
import com.latiao.reader.ui.theme.bouncyClickable
import com.latiao.reader.ui.theme.PressIconButton
import com.latiao.reader.ui.theme.PressTextButton

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.latiao.reader.ReaderApplication
import com.latiao.reader.data.rss.RssArticle
import com.latiao.reader.data.rss.RssCatalog
import com.latiao.reader.data.rss.RssFeed
import com.latiao.reader.ui.common.RemoteImage
import com.latiao.reader.ui.settings.SettingsSheet
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroChip
import com.latiao.reader.ui.theme.MetroPageHeader
import com.latiao.reader.ui.theme.MetroPalette
import com.latiao.reader.ui.theme.MetroSquareButton
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun RssListScreen(
    vm: RssViewModel,
    onOpenArticle: (Long) -> Unit
) {
    val feeds by vm.feeds.collectAsState()
    val articles by vm.articles.collectAsState()
    val selected by vm.selectedFeedId.collectAsState()
    val categories by vm.categories.collectAsState()
    val selectedCategory by vm.selectedCategory.collectAsState()
    val recommendedOnly by vm.recommendedOnly.collectAsState()
    val ui by vm.ui.collectAsState()
    val c = LocalMetroColors.current
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(ui.toast) {
        ui.toast?.let { snackbar.showSnackbar(it); vm.consumeToast() }
    }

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
    val categoryOf: (Long) -> String = { id ->
        feeds.firstOrNull { it.id == id }?.category ?: RssCatalog.UNCATEGORIZED
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(c.background)
        ) {
            MetroPageHeader(
                title = "RSS 订阅",
                trailing = {
                    if (ui.refreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    } else {
                        MetroSquareButton(
                            icon = Icons.Default.Refresh,
                            contentDescription = "刷新全部",
                            onClick = vm::refresh
                        )
                        Spacer(Modifier.width(2.dp))
                    }
                    MetroSquareButton(
                        icon = Icons.Default.Add,
                        contentDescription = "订阅与分类管理",
                        onClick = vm::openFeedManager
                    )
                }
            )

            // 第一排：分类（内置七类 + 用户自定义）—— Metro 方形实底 chip
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MetroChip("全部", selectedCategory == null && !recommendedOnly) {
                    vm.selectCategory(null); vm.selectFeed(0L)
                }
                MetroChip("★ 推荐", recommendedOnly) { vm.toggleRecommendedOnly() }
                categories.forEach { cat ->
                    MetroChip(cat, selectedCategory == cat) {
                        vm.selectCategory(if (selectedCategory == cat) null else cat)
                    }
                }
                MetroChip("＋ 管理", false) { vm.openFeedManager() }
            }

            // 第二排：订阅源（选了分类时只显示该分类下的源）
            val visibleFeeds = if (selectedCategory == null) feeds
            else feeds.filter { it.category == selectedCategory }
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MetroChip("全部源", selected == 0L) { vm.selectFeed(0L) }
                visibleFeeds.forEach { f ->
                    MetroChip(f.title, selected == f.id) { vm.selectFeed(f.id) }
                }
                MetroChip("＋ 订阅", false) { vm.openFeedManager() }
            }

            if (ui.refreshing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    ui.refreshProgress,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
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
                            recommendedOnly -> "还没有标为★推荐的订阅源"
                            selectedCategory != null -> "「$selectedCategory」下还没有文章"
                            else -> "这个源还没有文章"
                        }
                        Text(tip, style = MaterialTheme.typography.titleMedium, color = c.text)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (feeds.isEmpty()) "点右上角 ＋ 添加 RSS 地址"
                            else "点右上角刷新按钮拉取最新文章",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                    }
                }
                return@Column
            }

            // 双列错落信息流（小红书式概览），但每张卡片都是 Metro 硬边纯色磁贴：
            // 大图 / 纯色占位 + 实底分类标签 + Light 标题，没有圆角、阴影和描边。
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(2.dp),
                verticalItemSpacing = 2.dp,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(articles, key = { it.id }) { a ->
                    MetroFeedCard(
                        article = a,
                        feedTitle = feedTitleOf(a.feedId),
                        category = categoryOf(a.feedId),
                        recommended = feeds.firstOrNull { it.id == a.feedId }?.recommended == true,
                        onClick = { vm.markRead(a.id); onOpenArticle(a.id) }
                    )
                }
            }
        }
    }

    if (vm.showFeedManager) {
        ModalBottomSheet(onDismissRequest = vm::closeFeedManager) {
            FeedManager(
                feeds = feeds,
                categories = categories,
                isBuiltin = vm::isBuiltinCategory,
                onToggle = { id, enabled -> vm.setFeedEnabled(id, enabled) },
                onDelete = { id -> vm.deleteFeed(id) },
                onAdd = { title, url, category, cb -> vm.addFeed(title, url, category, cb) },
                onSetCategory = { id, c -> vm.setFeedCategory(id, c) },
                onSetRecommended = { id, on -> vm.setFeedRecommended(id, on) },
                onAddCategory = vm::addCategory,
                onRenameCategory = vm::renameCategory,
                onRemoveCategory = vm::removeCategory
            )
        }
    }
    // 设置面板统一由 AppNav 的底栏第 4 项拉起，这里不再自己弹一份
}

/**
 * Metro 信息流卡片：图片在上、文字在下，2dp 硬缝分隔。
 * 没有头图的条目不是空白，而是退化成一块分类色磁贴 —— 这正是 WP 磁贴的语义。
 */
@Composable
private fun MetroFeedCard(
    article: RssArticle,
    feedTitle: String,
    category: String,
    recommended: Boolean,
    onClick: () -> Unit
) {
    val c = LocalMetroColors.current
    val tileColor = MetroPalette.forCategory(category)
    // 按 id 稳定地错开图片高度，制造瀑布感；同一篇滚回来高度不变
    val ratio = when ((article.id % 4).toInt()) {
        0 -> 1.05f
        1 -> 0.82f
        2 -> 1.28f
        else -> 0.94f
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (article.read) 0.62f else 1f)
            .background(c.surfaceAlt)
            .bouncyClickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (article.imageUrl.isNotBlank()) Modifier.aspectRatio(ratio)
                    else Modifier.height(112.dp)
                )
        ) {
            RemoteImage(
                url = article.imageUrl,
                placeholderColor = tileColor,
                placeholderLabel = category,
                modifier = Modifier.fillMaxSize(),
                contentDescription = article.title
            )
            // 左上角：分类实底标签
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .background(tileColor)
                    .padding(horizontal = 7.dp, vertical = 4.dp)
            ) {
                Text(
                    if (recommended) "★ $category" else category,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
            }
            if (article.translatedText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .background(c.accent)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text("译", color = c.onAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(
                article.title,
                style = MaterialTheme.typography.titleSmall,
                color = c.text,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            if (article.summary.isNotBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    article.summary.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                listOf(feedTitle, formatTime(article.publishedAt))
                    .filter { it.isNotBlank() }
                    .joinToString("  ·  "),
                style = MaterialTheme.typography.labelSmall,
                color = c.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedManager(
    feeds: List<RssFeed>,
    categories: List<String>,
    isBuiltin: (String) -> Boolean,
    onToggle: (Long, Boolean) -> Unit,
    onDelete: (Long) -> Unit,
    onAdd: (String, String, String, (Boolean, String) -> Unit) -> Unit,
    onSetCategory: (Long, String) -> Unit,
    onSetRecommended: (Long, Boolean) -> Unit,
    onAddCategory: (String) -> Unit,
    onRenameCategory: (String, String) -> Unit,
    onRemoveCategory: (String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var tip by remember { mutableStateOf<String?>(null) }
    var newCategory by remember { mutableStateOf("") }
    var addCategory by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var renameValue by remember { mutableStateOf("") }

    // 可选分类：全部内置 + 自定义 + 未分类
    val categoryOptions = remember(categories) { categories + RssCatalog.UNCATEGORIZED }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 28.dp)
    ) {
        Text("分类管理", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "所有分类都可新建、改名、删除（包括预置分类）。删除分类不会删订阅源，只会把它们移回「未分类」；给订阅源点「★ 推荐」可让它优先出现在头条。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newCategory,
                onValueChange = { newCategory = it },
                label = { Text("新分类名称") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            PressTextButton(onClick = {
                if (newCategory.isNotBlank()) {
                    onAddCategory(newCategory)
                    newCategory = ""
                }
            }) { Text("新建") }
        }
        Spacer(Modifier.height(6.dp))
        categories.forEach { c ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    c,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    if (isBuiltin(c)) "预置" else "自定义",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(6.dp))
                PressIconButton(onClick = {
                    renameTarget = c; renameValue = c
                }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "重命名分类", modifier = Modifier.size(17.dp))
                }
                PressIconButton(onClick = { onRemoveCategory(c) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = "删除分类", modifier = Modifier.size(17.dp))
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text("已添加的订阅源", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        if (feeds.isEmpty()) {
            Text(
                "还没有订阅源，在下面添加 RSS 地址",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        feeds.forEach { f ->
            var catMenu by remember(f.id) { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(f.title, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        f.url,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (f.lastError.isNotBlank()) {
                        Text(
                            f.lastError,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    // 点这里改分类
                    Box {
                        PressTextButton(onClick = { catMenu = true }) {
                            Text(
                                "分类：${f.category}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        DropdownMenu(expanded = catMenu, onDismissRequest = { catMenu = false }) {
                            categoryOptions.forEach { c ->
                                DropdownMenuItem(
                                    text = { Text(c) },
                                    onClick = { catMenu = false; onSetCategory(f.id, c) }
                                )
                            }
                        }
                    }
                }
                PressIconButton(onClick = { onSetRecommended(f.id, !f.recommended) }) {
                    Text(
                        if (f.recommended) "★" else "☆",
                        color = if (f.recommended) Color(0xFFE8A838)
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 18.sp
                    )
                }
                Switch(checked = f.enabled, onCheckedChange = { onToggle(f.id, it) })
                PressIconButton(onClick = { onDelete(f.id) }) {
                    Icon(Icons.Default.Delete, contentDescription = "删除")
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("添加订阅源", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("名称（可选）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("RSS 地址") },
            singleLine = true,
            placeholder = { Text("https://example.com/feed.xml") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        // 添加时选分类
        var addMenu by remember { mutableStateOf(false) }
        Box {
            PressTextButton(onClick = { addMenu = true }) {
                Text("归入分类：${addCategory ?: RssCatalog.UNCATEGORIZED}")
                Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                categoryOptions.forEach { c ->
                    DropdownMenuItem(
                        text = { Text(c) },
                        onClick = { addMenu = false; addCategory = c }
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        PressTextButton(
            onClick = {
                onAdd(title, url, addCategory ?: RssCatalog.UNCATEGORIZED) { ok, msg ->
                    tip = msg
                    if (ok) { title = ""; url = "" }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("添加并抓取") }

        tip?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }

    // 重命名对话框
    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名分类") },
            text = {
                OutlinedTextField(
                    value = renameValue,
                    onValueChange = { renameValue = it },
                    singleLine = true,
                    label = { Text("新名称") }
                )
            },
            confirmButton = {
                PressTextButton(onClick = {
                    if (renameValue.isNotBlank()) onRenameCategory(target, renameValue)
                    renameTarget = null
                }) { Text("确定") }
            },
            dismissButton = { PressTextButton(onClick = { renameTarget = null }) { Text("取消") } }
        )
    }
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
