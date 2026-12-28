package com.latiao.reader.ui.shelf

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.data.collections.CollectionItem
import com.latiao.reader.model.Book
import com.latiao.reader.ui.common.BookCover
import com.latiao.reader.ui.common.CollectionEditDialog
import com.latiao.reader.ui.common.CollectionSwatch
import com.latiao.reader.ui.common.FlipTile
import com.latiao.reader.ui.common.tileOutline
import com.latiao.reader.ui.common.tileScrim
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroPalette
import com.latiao.reader.ui.theme.MetroPivotHeader
import com.latiao.reader.ui.theme.MetroSquareButton
import com.latiao.reader.ui.theme.PressButton
import com.latiao.reader.ui.theme.PressIconButton
import com.latiao.reader.ui.theme.PressOutlinedButton
import com.latiao.reader.ui.theme.PressTextButton
import com.latiao.reader.ui.theme.bouncyClickable
import com.latiao.reader.ui.theme.bouncyCombinedClickable

/**
 * 书架（v3.2 · Windows 10 Mobile 动态磁贴）：
 * - 顶部 Pivot 大字「书架 / 订阅」，点灰色「订阅」切到 RSS；
 * - 继续阅读大磁贴：封面 → 进度 → 继续 三面 Flip；
 * - 我的书单：封面 2×2 拼贴磁贴，翻面为数量 / 简介；
 * - 全部藏书：封面满铺的方形磁贴，读过的书翻面显示已读百分比；
 * - 长按书可「加入书单…」或「移出书架」；长按书单磁贴打开编辑 / 排序 / 删除。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfScreen(
    vm: ShelfViewModel,
    onOpenBook: (Book) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenBadges: () -> Unit = {},
    onOpenDiscover: () -> Unit = {},
    onOpenRss: () -> Unit = {}
) {
    val books by vm.books.collectAsState()
    val visibleBooks by vm.visibleBooks.collectAsState()
    val booklists by vm.booklists.collectAsState()
    val collectionsState by vm.collectionsState.collectAsState()
    val selectedBooklistId by vm.selectedBooklist.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val liveTiles = prefs.liveTiles
    val c = LocalMetroColors.current
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<Book?>(null) }
    var actionBook by remember { mutableStateOf<Book?>(null) }
    var pickBook by remember { mutableStateOf<Book?>(null) }
    var showNewBooklist by remember { mutableStateOf(false) }
    var editBooklist by remember { mutableStateOf<CollectionItem?>(null) }
    var deleteBooklist by remember { mutableStateOf<CollectionItem?>(null) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> vm.importFiles(uris) }

    LaunchedEffect(Unit) { vm.importPending() }
    LaunchedEffect(vm.toastMessage) {
        vm.toastMessage?.let {
            snackbarHostState.showSnackbar(it)
            vm.consumeToast()
        }
    }
    LaunchedEffect(booklists, selectedBooklistId) { vm.ensureSelectionValid() }

    val lastRead = books.maxByOrNull { it.lastReadAt }?.takeIf { it.lastReadAt > 0 }
    val selectedBooklist = booklists.firstOrNull { it.id == selectedBooklistId }
    val booksByList: Map<String, List<Book>> = remember(books, collectionsState) {
        val map = LinkedHashMap<String, MutableList<Book>>()
        books.forEach { b ->
            (collectionsState.bookLinks[b.id.toString()] ?: emptyList()).forEach { cid ->
                map.getOrPut(cid) { mutableListOf() }.add(b)
            }
        }
        map
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(c.background)
        ) {
            MetroPivotHeader(
                title = "书架",
                nextTitle = "订阅",
                onNext = onOpenRss,
                trailing = {
                    MetroSquareButton(
                        icon = Icons.Default.LibraryBooks,
                        contentDescription = "逛书库",
                        onClick = onOpenDiscover,
                        size = 36.dp
                    )
                    Spacer(Modifier.width(2.dp))
                    MetroSquareButton(
                        icon = Icons.Default.Add,
                        contentDescription = "导入图书",
                        onClick = { launcher.launch(arrayOf("*/*")) },
                        size = 36.dp
                    )
                    Spacer(Modifier.width(2.dp))
                    MetroSquareButton(
                        icon = Icons.Default.Star,
                        contentDescription = "我的勋章",
                        onClick = onOpenBadges,
                        size = 36.dp
                    )
                }
            )

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (vm.importState.running) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            "正在导入 ${vm.importState.done}/${vm.importState.total} …",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.accent,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }

                // 继续阅读：WP10 大磁贴（仅全部藏书显示）
                if (lastRead != null && !vm.importState.running && selectedBooklistId == null) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "continue-tile") {
                        ContinueTile(
                            book = lastRead,
                            live = liveTiles,
                            onClick = { onOpenBook(lastRead) }
                        )
                    }
                }

                // 我的书单
                item(span = { GridItemSpan(maxLineSpan) }, key = "booklist-head") {
                    SectionHead("我的书单") {
                        Text("${booklists.size} 个", color = c.muted, fontSize = 12.sp)
                    }
                }
                items(booklists, key = { "bl-${it.id}" }) { bl ->
                    val selected = selectedBooklistId == bl.id
                    BooklistTile(
                        item = bl,
                        books = booksByList[bl.id].orEmpty(),
                        selected = selected,
                        live = liveTiles,
                        onClick = { vm.selectBooklist(if (selected) null else bl.id) },
                        onEdit = { editBooklist = bl },
                        onMoveUp = { vm.moveBooklist(bl.id, -1) },
                        onMoveDown = { vm.moveBooklist(bl.id, 1) },
                        onDelete = { deleteBooklist = bl }
                    )
                }
                item(key = "new-booklist") {
                    NewBooklistTile { showNewBooklist = true }
                }

                // 选中书单时的信息条
                if (selectedBooklist != null) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "selected-booklist") {
                        SelectedBooklistBar(
                            item = selectedBooklist,
                            onEdit = { editBooklist = selectedBooklist },
                            onClear = { vm.selectBooklist(null) }
                        )
                    }
                }

                item(span = { GridItemSpan(maxLineSpan) }, key = "books-head") {
                    SectionHead(if (selectedBooklist != null) "书单里的书" else "全部藏书") {
                        if (selectedBooklist != null) {
                            Text(
                                "全部藏书 ›",
                                color = c.accent,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .bouncyClickable { vm.selectBooklist(null) }
                                    .padding(4.dp)
                            )
                        } else {
                            Text("${visibleBooks.size} 本 · 最近阅读优先", color = c.muted, fontSize = 12.sp)
                        }
                    }
                }

                if (visibleBooks.isEmpty() && !vm.importState.running) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                        EmptyShelf(
                            selectedBooklist = selectedBooklist,
                            onImport = { launcher.launch(arrayOf("*/*")) },
                            onOpenDiscover = onOpenDiscover,
                            onOpenSettings = onOpenSettings
                        )
                    }
                } else {
                    items(visibleBooks, key = { "book-${it.id}" }) { book ->
                        BookTile(
                            book = book,
                            live = liveTiles,
                            onClick = { onOpenBook(book) },
                            onLongClick = { actionBook = book }
                        )
                    }
                }
            }
        }
    }

    // 长按书：操作菜单
    actionBook?.let { book ->
        AlertDialog(
            onDismissRequest = { actionBook = null },
            title = { Text(book.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    PressTextButton(onClick = { pickBook = book; actionBook = null }) { Text("加入书单…") }
                    PressTextButton(onClick = { pendingDelete = book; actionBook = null }) {
                        Text("移出书架", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { PressTextButton(onClick = { actionBook = null }) { Text("取消") } }
        )
    }

    // 加入书单（多选 + 新建）
    pickBook?.let { book ->
        BooklistPickDialog(
            book = book,
            booklists = booklists,
            linked = (collectionsState.bookLinks[book.id.toString()] ?: emptyList()).toSet(),
            onToggle = { blId -> vm.toggleBookInBooklist(book.id, blId) },
            onCreateAndPick = { name ->
                val item = vm.addBooklist(name)
                if (item != null) vm.toggleBookInBooklist(book.id, item.id)
                item != null
            },
            onDismiss = { pickBook = null }
        )
    }

    if (showNewBooklist) {
        CollectionEditDialog(
            title = "新建书单",
            initial = null,
            onDismiss = { showNewBooklist = false },
            onSave = { name, note, cover, color ->
                vm.addBooklist(name, note, cover, color)
                showNewBooklist = false
            }
        )
    }

    editBooklist?.let { bl ->
        CollectionEditDialog(
            title = "编辑书单",
            initial = bl,
            onDismiss = { editBooklist = null },
            onSave = { name, note, cover, color ->
                vm.updateBooklist(bl.id, name, note, cover, color)
                editBooklist = null
            }
        )
    }

    deleteBooklist?.let { bl ->
        AlertDialog(
            onDismissRequest = { deleteBooklist = null },
            title = { Text("删除书单") },
            text = { Text("删除「${bl.name}」？书单里的书不会被删除，只是不再属于这个书单。") },
            confirmButton = {
                PressTextButton(onClick = {
                    vm.removeBooklist(bl.id)
                    deleteBooklist = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { PressTextButton(onClick = { deleteBooklist = null }) { Text("取消") } }
        )
    }

    pendingDelete?.let { book ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("移出书架") },
            text = { Text("《${book.title}》及其书签、笔记都会被删除，原文件不受影响。") },
            confirmButton = {
                PressTextButton(onClick = {
                    vm.deleteBook(book)
                    pendingDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { PressTextButton(onClick = { pendingDelete = null }) { Text("取消") } }
        )
    }
}

/* ============================================================ 磁贴组件 */

@Composable
private fun SectionHead(title: String, trailing: @Composable () -> Unit = {}) {
    val c = LocalMetroColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Text(
            title,
            color = c.text,
            fontSize = 22.sp,
            fontWeight = FontWeight.Light,
            modifier = Modifier.weight(1f)
        )
        trailing()
    }
}

/** 继续阅读：封面 → 阅读进度 → 继续 三面 Flip */
@Composable
private fun ContinueTile(book: Book, live: Boolean, onClick: () -> Unit) {
    val c = LocalMetroColors.current
    val ratio = book.ratio.coerceIn(0f, 1f)
    FlipTile(
        pages = 3,
        key = book.id to book.lastReadAt,
        enabled = live,
        intervalMs = 8000L,
        startDelayMs = 2500L,
        modifier = Modifier.fillMaxWidth().height(206.dp),
        onClick = { onClick() }
    ) { page ->
        when (page) {
            0 -> Box(Modifier.fillMaxSize()) {
                BookCover(
                    title = book.title,
                    coverPath = book.coverPath,
                    type = book.type,
                    modifier = Modifier.fillMaxSize()
                )
                Box(Modifier.fillMaxSize().background(tileScrim()))
                Text(
                    "继续阅读",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(16.dp)
                )
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        book.title,
                        color = Color.White,
                        fontSize = 30.sp,
                        lineHeight = 34.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${book.author.ifBlank { "未知作者" }} · 已读 ${(ratio * 100).toInt()}%",
                        color = Color.White.copy(alpha = 0.84f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(4.dp).background(Color(0x55FFFFFF))) {
                        Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(Color.White))
                    }
                }
            }
            1 -> Box(Modifier.fillMaxSize().background(c.accent).padding(16.dp)) {
                Text(
                    "阅读进度",
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart)
                )
                Text(
                    "${(ratio * 100).toInt()}%",
                    color = Color.White,
                    fontSize = 68.sp,
                    lineHeight = 72.sp,
                    fontWeight = FontWeight.Light,
                    modifier = Modifier.align(Alignment.CenterStart)
                )
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                    Text(
                        book.title,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().height(4.dp).background(Color(0x55FFFFFF))) {
                        Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(Color.White))
                    }
                }
            }
            else -> Box(Modifier.fillMaxSize().background(Color(0xFF1B1B1B)).padding(16.dp)) {
                Text(
                    "继续阅读",
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart)
                )
                Text(
                    "《${book.title}》",
                    color = Color.White,
                    fontSize = 26.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.Light,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterStart)
                )
                Text(
                    "点一下，回到上次读到的位置",
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomStart)
                )
            }
        }
    }
}

/** 书单磁贴：2×2 封面拼贴 ↔ 数量 / 简介 */
@Composable
private fun BooklistTile(
    item: CollectionItem,
    books: List<Book>,
    selected: Boolean,
    live: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    val c = LocalMetroColors.current
    val color = MetroPalette.parseHex(item.color)
    var menu by remember(item.id) { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f).tileOutline(selected, c.text)) {
        FlipTile(
            pages = 2,
            key = item.id,
            enabled = live,
            intervalMs = 9000L,
            startDelayMs = 3600L,
            modifier = Modifier.fillMaxSize(),
            onClick = { onClick() },
            onLongClick = { menu = true }
        ) { page ->
            if (page == 0) {
                Box(Modifier.fillMaxSize().background(color)) {
                    if (books.isNotEmpty()) {
                        Column(Modifier.fillMaxSize()) {
                            Row(Modifier.fillMaxWidth().weight(1f)) {
                                MosaicCell(books.getOrNull(0), Modifier.weight(1f).fillMaxHeight())
                                MosaicCell(books.getOrNull(1), Modifier.weight(1f).fillMaxHeight())
                            }
                            Row(Modifier.fillMaxWidth().weight(1f)) {
                                MosaicCell(books.getOrNull(2), Modifier.weight(1f).fillMaxHeight())
                                MosaicCell(books.getOrNull(3), Modifier.weight(1f).fillMaxHeight())
                            }
                        }
                        Box(Modifier.fillMaxSize().background(tileScrim()))
                    }
                    Text(
                        "书单",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 11.sp,
                        letterSpacing = 1.sp,
                        modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                    )
                    Text(
                        "${item.name} · ${books.size} 本",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                    )
                }
            } else {
                Box(Modifier.fillMaxSize().background(color).padding(12.dp)) {
                    Text(
                        "书单",
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 11.sp,
                        letterSpacing = 1.sp,
                        modifier = Modifier.align(Alignment.TopStart)
                    )
                    Text(
                        "${books.size}",
                        color = Color.White,
                        fontSize = 46.sp,
                        lineHeight = 50.sp,
                        fontWeight = FontWeight.Light,
                        modifier = Modifier.align(Alignment.CenterStart)
                    )
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                        Text(
                            item.name,
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Light,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            item.note.ifBlank { "点开查看这个书单" },
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        // 右上角 ⋯：不抢磁贴主体，长按也可以打开
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(30.dp)
                .background(Color(0x55000000))
                .clickable { menu = true },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.MoreVert, contentDescription = "书单操作", tint = Color.White, modifier = Modifier.size(16.dp))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("编辑资料（封面 / 简介 / 色块）") }, onClick = { menu = false; onEdit() })
            DropdownMenuItem(text = { Text("上移") }, onClick = { menu = false; onMoveUp() })
            DropdownMenuItem(text = { Text("下移") }, onClick = { menu = false; onMoveDown() })
            DropdownMenuItem(
                text = { Text("删除书单", color = MaterialTheme.colorScheme.error) },
                onClick = { menu = false; onDelete() }
            )
        }
    }
}

@Composable
private fun MosaicCell(book: Book?, modifier: Modifier = Modifier) {
    Box(modifier.background(Color(0xFF1F1F1F))) {
        if (book != null) {
            BookCover(
                title = book.title,
                coverPath = book.coverPath,
                type = book.type,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun NewBooklistTile(onClick: () -> Unit) {
    val c = LocalMetroColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(c.surfaceAlt)
            .bouncyClickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Icon(Icons.Default.Add, contentDescription = null, tint = c.accent, modifier = Modifier.size(30.dp))
        Text("新建书单", color = c.accent, fontSize = 17.sp, fontWeight = FontWeight.Light)
    }
}

@Composable
private fun SelectedBooklistBar(item: CollectionItem, onEdit: () -> Unit, onClear: () -> Unit) {
    val c = LocalMetroColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surfaceAlt)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CollectionSwatch(item, 34.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                item.note.ifBlank { "还没有简介" },
                color = c.muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        PressTextButton(onClick = onEdit) { Text("编辑资料") }
        PressTextButton(onClick = onClear) { Text("收起", color = c.muted) }
    }
}

@Composable
private fun EmptyShelf(
    selectedBooklist: CollectionItem?,
    onImport: () -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val c = LocalMetroColors.current
    Box(
        modifier = Modifier.fillMaxWidth().height(260.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 16.dp)) {
            Icon(
                Icons.AutoMirrored.Filled.MenuBook,
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = c.muted
            )
            Spacer(Modifier.height(12.dp))
            if (selectedBooklist != null) {
                Text("「${selectedBooklist.name}」里还没有书", style = MaterialTheme.typography.titleMedium, color = c.text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "长按任意一本书 →「加入书单…」，一本书可以同时放进多个书单",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted
                )
            } else {
                Text("书架还空着", style = MaterialTheme.typography.titleMedium, color = c.text)
                Spacer(Modifier.height(4.dp))
                Text("点右上角 ＋ 导入 EPUB / PDF / TXT / MD，或去书库找书", style = MaterialTheme.typography.bodySmall, color = c.muted)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    PressButton(onClick = onImport) { Text("导入图书") }
                    PressOutlinedButton(onClick = onOpenDiscover) { Text("逛书库") }
                    PressOutlinedButton(onClick = onOpenSettings) { Text("设置") }
                }
            }
        }
    }
}

/** 藏书磁贴：封面满铺；读过的书第二面翻到进度 */
@Composable
private fun BookTile(book: Book, live: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val c = LocalMetroColors.current
    val ratio = book.ratio.coerceIn(0f, 1f)
    val pages = if (ratio > 0f) 2 else 1
    FlipTile(
        pages = pages,
        key = book.id to ratio,
        enabled = live,
        intervalMs = 11000L,
        startDelayMs = 4800L + (book.id % 4) * 900L,
        modifier = Modifier.fillMaxWidth().aspectRatio(1f).background(c.surfaceAlt),
        onClick = { onClick() },
        onLongClick = { onLongClick() }
    ) { page ->
        if (page == 0) {
            Box(Modifier.fillMaxSize()) {
                BookCover(
                    title = book.title,
                    coverPath = book.coverPath,
                    type = book.type,
                    modifier = Modifier.fillMaxSize()
                )
                Box(Modifier.fillMaxSize().background(tileScrim()))
                Text(
                    book.type.name,
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 10.sp,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                )
                Column(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, bottom = 12.dp)) {
                    Text(
                        book.title,
                        color = Color.White,
                        fontSize = 17.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (ratio > 0f) "已读 ${(ratio * 100).toInt()}%" else "未开始",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 10.sp
                    )
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color(0x55FFFFFF))) {
                    Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(Color.White))
                }
            }
        } else {
            Box(Modifier.fillMaxSize().background(c.accent).padding(12.dp)) {
                Text(
                    "阅读进度",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 10.sp,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart)
                )
                Text(
                    "${(ratio * 100).toInt()}%",
                    color = Color.White,
                    fontSize = 52.sp,
                    lineHeight = 56.sp,
                    fontWeight = FontWeight.Light,
                    modifier = Modifier.align(Alignment.CenterStart)
                )
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                    Text(
                        book.title,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        book.author.ifBlank { "未知作者" },
                        color = Color.White.copy(alpha = 0.82f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** 加入书单弹窗：多选 + 新建书单并自动加入 */
@Composable
private fun BooklistPickDialog(
    book: Book,
    booklists: List<CollectionItem>,
    linked: Set<String>,
    onToggle: (String) -> Unit,
    onCreateAndPick: (String) -> Boolean,
    onDismiss: () -> Unit
) {
    val c = LocalMetroColors.current
    var newName by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("加入书单 · ${book.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (booklists.isEmpty()) {
                    Text("还没有书单，在下面新建一个。", style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
                booklists.forEach { bl ->
                    val checked = bl.id in linked
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .bouncyClickable { onToggle(bl.id) }
                            .padding(vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = checked, onCheckedChange = { onToggle(bl.id) })
                        CollectionSwatch(bl, 22.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(bl.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("新建书单…") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(6.dp))
                    PressTextButton(onClick = {
                        if (newName.isBlank()) { hint = "请输入书单名"; return@PressTextButton }
                        if (onCreateAndPick(newName.trim())) {
                            newName = ""
                            hint = null
                        } else {
                            hint = "书单名为空或与已有书单重复"
                        }
                    }) { Text("新建") }
                }
                hint?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "一本书可以同时放进多个书单，就像一首歌可以出现在多个歌单。",
                    style = MaterialTheme.typography.labelSmall, color = c.muted
                )
            }
        },
        confirmButton = { PressTextButton(onClick = onDismiss) { Text("完成") } }
    )
}
