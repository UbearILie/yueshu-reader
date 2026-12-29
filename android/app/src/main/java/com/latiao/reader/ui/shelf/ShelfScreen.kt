package com.latiao.reader.ui.shelf

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.latiao.reader.data.collections.CollectionItem
import com.latiao.reader.model.Book
import com.latiao.reader.ui.common.BookCover
import com.latiao.reader.ui.common.CollectionEditDialog
import com.latiao.reader.ui.common.CollectionSwatch
import com.latiao.reader.ui.common.FlipTile
import com.latiao.reader.ui.common.MetroCmd
import com.latiao.reader.ui.common.MetroConfirmDialog
import com.latiao.reader.ui.common.MetroMenuPanel
import com.latiao.reader.ui.common.MetroPageBar
import com.latiao.reader.ui.common.MetroSquareCheckbox
import com.latiao.reader.ui.common.MetroStatusMessage
import com.latiao.reader.ui.common.formatColor
import com.latiao.reader.ui.common.tileOutline
import com.latiao.reader.ui.common.tileScrim
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroPalette
import com.latiao.reader.ui.theme.bouncyClickable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 书架（v3.3 · WP10 Pivot 页之一）：
 * - 顶部由 AppNav 的 Pivot 标题条负责；页内第一行是 MetroPageBar（摘要 + 2 命令 + ⋯）
 * - 继续阅读三面 Flip；书单 2×2 拼贴；藏书 2 列磁贴（真实封面满铺，无真实封面用格式色纯色文字磁贴）
 * - 磁贴不再有进度条，只留「已读 x%」文字
 * - 长按书进入选择模式（加入书单 / 移出书架 / 取消）；长按书单磁贴弹锚定扁平菜单
 */
@Composable
fun ShelfScreen(
    vm: ShelfViewModel,
    onOpenBook: (Book) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenBadges: () -> Unit = {},
    onOpenDiscover: () -> Unit = {},
    onOpenRss: () -> Unit = {},
    onOpenSearch: () -> Unit = {}
) {
    val books by vm.books.collectAsState()
    val visibleBooks by vm.visibleBooks.collectAsState()
    val booklists by vm.booklists.collectAsState()
    val collectionsState by vm.collectionsState.collectAsState()
    val selectedBooklistId by vm.selectedBooklist.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val liveTiles = prefs.liveTiles
    val c = LocalMetroColors.current
    val toastMessage = vm.toastMessage

    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<Long>()) }
    var pickIds by remember { mutableStateOf(listOf<Long>()) }
    var pendingDeleteBooks by remember { mutableStateOf<List<Book>>(emptyList()) }
    var editBooklist by remember { mutableStateOf<CollectionItem?>(null) }
    var newBooklistOpen by remember { mutableStateOf(false) }
    var deleteBooklist by remember { mutableStateOf<CollectionItem?>(null) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> vm.importFiles(uris) }

    LaunchedEffect(Unit) { vm.importPending() }
    LaunchedEffect(booklists, selectedBooklistId) { vm.ensureSelectionValid() }
    LaunchedEffect(books, selectionMode) {
        if (selectionMode) {
            val alive = books.map { it.id }.toSet()
            val next = selectedIds.intersect(alive)
            if (next != selectedIds) selectedIds = next
            if (next.isEmpty() && books.isNotEmpty()) selectionMode = false
        }
    }

    fun exitSelection() {
        selectionMode = false
        selectedIds = emptySet()
    }
    fun enterSelection(book: Book) {
        selectionMode = true
        selectedIds = selectedIds + book.id
    }

    val lastRead = books.maxByOrNull { it.lastReadAt }?.takeIf { it.lastReadAt > 0 }
    val selectedBooklist = booklists.firstOrNull { it.id == selectedBooklistId }
    val readingCount = books.count { it.ratio > 0f && it.ratio < 1f }
    val booksByList: Map<String, List<Book>> = remember(books, collectionsState) {
        val map = LinkedHashMap<String, MutableList<Book>>()
        books.forEach { b ->
            (collectionsState.bookLinks[b.id.toString()] ?: emptyList()).forEach { cid ->
                map.getOrPut(cid) { mutableListOf() }.add(b)
            }
        }
        map
    }

    BackHandler(enabled = pickIds.isNotEmpty()) { pickIds = emptyList() }
    BackHandler(enabled = selectionMode && pickIds.isEmpty()) { exitSelection() }

    Box(Modifier.fillMaxSize().background(c.background)) {
        Column(Modifier.fillMaxSize()) {
            if (selectionMode) {
                SelectionCommandBar(
                    count = selectedIds.size,
                    onAddToBooklist = { pickIds = selectedIds.toList() },
                    onRemove = { pendingDeleteBooks = books.filter { it.id in selectedIds } },
                    onCancel = { exitSelection() }
                )
            } else {
                MetroPageBar(
                    meta = "${books.size} 本藏书 · 在读 $readingCount 本",
                    primary = listOf(
                        MetroCmd(Icons.Default.Add, "导入") { launcher.launch(arrayOf("*/*")) },
                        MetroCmd(Icons.Default.Search, "搜索", onOpenSearch)
                    ),
                    more = listOf(
                        MetroCmd(Icons.Default.LibraryBooks, "书库", onOpenDiscover),
                        MetroCmd(Icons.Default.Star, "勋章", onOpenBadges)
                    )
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (vm.importState.running) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            "正在导入 ${vm.importState.done}/${vm.importState.total} …",
                            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                            color = c.accent,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }

                if (selectionMode) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "select-head") {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.Bottom) {
                            Text("选择书籍", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text("轻点可多选", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    gridItems(visibleBooks, key = { "sel-book-${it.id}" }) { book ->
                        BookTile(
                            book = book,
                            live = liveTiles,
                            selectionMode = true,
                            selected = book.id in selectedIds,
                            onClick = {
                                selectedIds = if (book.id in selectedIds) selectedIds - book.id else selectedIds + book.id
                            },
                            onLongClick = { enterSelection(book) }
                        )
                    }
                } else {
                    if (lastRead != null && !vm.importState.running && selectedBooklistId == null) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "continue-tile") {
                            ContinueTile(book = lastRead, live = liveTiles, onClick = { onOpenBook(lastRead) })
                        }
                    }

                    item(span = { GridItemSpan(maxLineSpan) }, key = "booklist-head") {
                        SectionHead("我的书单") {
                            Text("${booklists.size} 个", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    gridItems(booklists, key = { "bl-${it.id}" }) { bl ->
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
                    item(key = "new-booklist") { NewBooklistTile { newBooklistOpen = true } }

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
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .bouncyClickable { vm.selectBooklist(null) }
                                        .padding(4.dp)
                                )
                            } else {
                                Text("${visibleBooks.size} 本 · 最近阅读优先", color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
                        gridItems(visibleBooks, key = { "book-${it.id}" }) { book ->
                            BookTile(
                                book = book,
                                live = liveTiles,
                                selectionMode = false,
                                selected = false,
                                onClick = { onOpenBook(book) },
                                onLongClick = { enterSelection(book) }
                            )
                        }
                    }
                }
            }
        }

        MetroStatusMessage(
            text = toastMessage,
            onConsume = { vm.consumeToast() },
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
        )

        if (pickIds.isNotEmpty()) {
            BooklistPickPage(
                pickIds = pickIds,
                booklists = booklists,
                vm = vm,
                toastText = toastMessage,
                onConsumeToast = { vm.consumeToast() },
                onDone = {
                    pickIds = emptyList()
                    exitSelection()
                },
                onBack = { pickIds = emptyList() }
            )
        }
    }

    if (newBooklistOpen) {
        CollectionEditDialog(
            title = "新建书单",
            initial = null,
            onDismiss = { newBooklistOpen = false },
            onSave = { name, note, cover, color ->
                vm.addBooklist(name, note, cover, color)
                newBooklistOpen = false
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
        MetroConfirmDialog(
            title = "删除书单",
            text = "删除「${bl.name}」？书单里的书不会被删除，只是不再属于这个书单。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                vm.removeBooklist(bl.id)
                deleteBooklist = null
            },
            onDismiss = { deleteBooklist = null }
        )
    }
    if (pendingDeleteBooks.isNotEmpty()) {
        val one = pendingDeleteBooks.size == 1
        MetroConfirmDialog(
            title = "移出书架",
            text = if (one) "《${pendingDeleteBooks.first().title}》及其书签、笔记都会被删除，原文件不受影响。"
            else "选中的 ${pendingDeleteBooks.size} 本书及其书签、笔记都会被删除，原文件不受影响。",
            confirmText = "移出",
            danger = true,
            onConfirm = {
                pendingDeleteBooks.forEach { vm.deleteBook(it) }
                pendingDeleteBooks = emptyList()
                exitSelection()
            },
            onDismiss = { pendingDeleteBooks = emptyList() }
        )
    }
}

/* ============================================================ 页面内组件 */

@Composable
private fun SelectionCommandBar(count: Int, onAddToBooklist: () -> Unit, onRemove: () -> Unit, onCancel: () -> Unit) {
    val c = LocalMetroColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .background(c.surfaceAlt)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("已选 $count 项", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        SelectionAction("加入书单", enabled = count > 0, onClick = onAddToBooklist)
        Spacer(Modifier.width(4.dp))
        SelectionAction("移出书架", enabled = count > 0, danger = true, onClick = onRemove)
        Spacer(Modifier.width(4.dp))
        SelectionAction("取消", onClick = onCancel, muted = true)
    }
}

@Composable
private fun SelectionAction(
    label: String,
    enabled: Boolean = true,
    danger: Boolean = false,
    muted: Boolean = false,
    onClick: () -> Unit
) {
    val c = LocalMetroColors.current
    val color = when {
        !enabled -> c.muted.copy(alpha = 0.4f)
        danger -> Color(0xFFFF6B6B)
        muted -> c.muted
        else -> c.accent
    }
    Box(
        modifier = Modifier
            .bouncyClickable(enabled = enabled, scaleDown = 0.96f, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp)
    ) {
        Text(label, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun SectionHead(title: String, trailing: @Composable () -> Unit = {}) {
    val c = LocalMetroColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Text(
            title,
            color = c.text,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f)
        )
        trailing()
    }
}

/** 继续阅读：封面 → 阅读进度 → 回到上次位置 三面 Flip；无进度条 */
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
                if (book.hasRealCover) {
                    BookCover(
                        title = book.title,
                        coverPath = book.coverPath,
                        type = book.type,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(Modifier.fillMaxSize().background(tileScrim()))
                } else {
                    Box(Modifier.fillMaxSize().background(formatColor(book.type)))
                }
                Text(
                    "继续阅读",
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(16.dp)
                )
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        book.title,
                        color = Color.White,
                        fontSize = 30.sp,
                        lineHeight = 34.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${book.author.ifBlank { "未知作者" }} · 已读 ${(ratio * 100).toInt()}%",
                        color = Color.White.copy(alpha = 0.86f),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            1 -> Box(Modifier.fillMaxSize().background(c.accent).padding(16.dp)) {
                Text(
                    "阅读进度",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart)
                )
                Text(
                    "${(ratio * 100).toInt()}%",
                    color = Color.White,
                    fontSize = 62.sp,
                    lineHeight = 66.sp,
                    fontWeight = FontWeight.Light,
                    modifier = Modifier.align(Alignment.CenterStart)
                )
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                    Text(
                        book.title,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "上次阅读 ${formatDate(book.lastReadAt)}",
                        color = Color.White.copy(alpha = 0.86f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            else -> Box(Modifier.fillMaxSize().background(Color(0xFF1B1B1B)).padding(16.dp)) {
                Text(
                    "继续阅读",
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.TopStart)
                )
                Text(
                    "《${book.title}》",
                    color = Color.White,
                    fontSize = 24.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterStart)
                )
                Text(
                    "点一下，回到上次读到的位置",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.align(Alignment.BottomStart)
                )
            }
        }
    }
}

/** 书单磁贴：2×2 封面拼贴 ↔ 数量 / 简介；手机端长按弹锚定扁平菜单，不再有磁贴内 ⋯ 角标 */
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
    Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
        Box(Modifier.fillMaxSize().tileOutline(selected, c.accent)) {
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
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                        )
                        Text(
                            "${item.name} · ${books.size} 本",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                        )
                    }
                } else {
                    Box(Modifier.fillMaxSize().background(color).padding(12.dp)) {
                        Text(
                            "书单",
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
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
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                item.note.ifBlank { "点开查看这个书单" },
                                color = Color.White.copy(alpha = 0.8f),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        if (menu) {
            Popup(
                alignment = Alignment.TopEnd,
                offset = IntOffset(0, 8),
                onDismissRequest = { menu = false },
                properties = PopupProperties(focusable = true)
            ) {
                MetroMenuPanel(
                    listOf(
                        "编辑资料" to { menu = false; onEdit() },
                        "上移" to { menu = false; onMoveUp() },
                        "下移" to { menu = false; onMoveDown() },
                        "删除书单" to { menu = false; onDelete() }
                    )
                )
            }
        }
    }
}

@Composable
private fun MosaicCell(book: Book?, modifier: Modifier = Modifier) {
    if (book != null && book.hasRealCover) {
        Box(modifier.background(Color(0xFF1F1F1F))) {
            BookCover(
                title = book.title,
                coverPath = book.coverPath,
                type = book.type,
                modifier = Modifier.fillMaxSize()
            )
        }
    } else {
        val bg = if (book != null) formatColor(book.type) else Color(0xFF1F1F1F)
        Box(modifier.background(bg))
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
            .bouncyClickable(scaleDown = 0.97f, onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Icon(Icons.Default.Add, contentDescription = null, tint = c.accent, modifier = Modifier.size(30.dp))
        Text("新建书单", color = c.accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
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
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(Modifier.bouncyClickable(scaleDown = 0.96f, onClick = onEdit).padding(8.dp)) {
            Text("编辑资料", color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.bouncyClickable(scaleDown = 0.96f, onClick = onClear).padding(8.dp)) {
            Text("收起", color = c.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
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
                Text("「${selectedBooklist.name}」里还没有书", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold), color = c.text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "长按任意一本书 →「加入书单」，一本书可以同时放进多个书单",
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = c.muted
                )
            } else {
                Text("书架还空着", style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold), color = c.text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "点上方「导入」导入 EPUB / PDF / TXT / MD，或在 ⋯ 菜单里去书库找书",
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = c.muted
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EmptyAction("导入图书", primary = true, onClick = onImport)
                    EmptyAction("逛书库", onClick = onOpenDiscover)
                    EmptyAction("设置", onClick = onOpenSettings)
                }
            }
        }
    }
}

@Composable
private fun EmptyAction(label: String, primary: Boolean = false, onClick: () -> Unit) {
    val c = LocalMetroColors.current
    Box(
        Modifier
            .background(if (primary) c.accent else c.surfaceAlt)
            .bouncyClickable(scaleDown = 0.97f, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(label, color = if (primary) Color.White else c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** 藏书磁贴：真实封面满铺；无真实封面用格式色纯色文字磁贴；去进度条；支持选择模式 */
@Composable
private fun BookTile(
    book: Book,
    live: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val c = LocalMetroColors.current
    val ratio = book.ratio.coerceIn(0f, 1f)
    val pages = if (ratio > 0f) 2 else 1
    Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
        Box(
            Modifier
                .fillMaxSize()
                .then(if (selected) Modifier.border(3.dp, c.accent) else Modifier)
        ) {
            FlipTile(
                pages = pages,
                key = book.id to ratio,
                enabled = live && !selectionMode,
                intervalMs = 11000L,
                startDelayMs = 4800L + (book.id % 4) * 900L,
                modifier = Modifier.fillMaxSize().background(formatColor(book.type)),
                onClick = { onClick() },
                onLongClick = { onLongClick() }
            ) { page ->
                if (page == 0) {
                    Box(Modifier.fillMaxSize()) {
                        if (book.hasRealCover) {
                            BookCover(
                                title = book.title,
                                coverPath = book.coverPath,
                                type = book.type,
                                modifier = Modifier.fillMaxSize()
                            )
                            Box(Modifier.fillMaxSize().background(tileScrim()))
                        } else {
                            Box(Modifier.fillMaxSize().background(formatColor(book.type)))
                        }
                        Text(
                            book.type.name,
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                        )
                        Column(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, end = 10.dp, bottom = 12.dp)) {
                            Text(
                                book.title,
                                color = Color.White,
                                fontSize = 17.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (ratio > 0f) "已读 ${(ratio * 100).toInt()}%" else "未开始",
                                color = Color.White.copy(alpha = 0.86f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                } else {
                    Box(Modifier.fillMaxSize().background(c.accent).padding(12.dp)) {
                        Text(
                            "阅读进度",
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            modifier = Modifier.align(Alignment.TopStart)
                        )
                        Text(
                            "${(ratio * 100).toInt()}%",
                            color = Color.White,
                            fontSize = 50.sp,
                            lineHeight = 54.sp,
                            fontWeight = FontWeight.Light,
                            modifier = Modifier.align(Alignment.CenterStart)
                        )
                        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                            Text(
                                book.title,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                book.author.ifBlank { "未知作者" },
                                color = Color.White.copy(alpha = 0.84f),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            if (selectionMode) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(24.dp)
                        .background(if (selected) c.accent else Color(0x99000000))
                        .border(1.5.dp, Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) Icon(Icons.Default.Check, contentDescription = "已选", tint = Color.White, modifier = Modifier.size(17.dp))
                }
            }
        }
    }
}

/** 加入书单：全屏页（多选 + 新建），替代旧的 AlertDialog */
@Composable
private fun BooklistPickPage(
    pickIds: List<Long>,
    booklists: List<CollectionItem>,
    vm: ShelfViewModel,
    toastText: String?,
    onConsumeToast: () -> Unit,
    onDone: () -> Unit,
    onBack: () -> Unit
) {
    val c = LocalMetroColors.current
    var newName by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize().background(c.background)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(start = 8.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(44.dp).bouncyClickable(scaleDown = 0.94f, onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = c.text)
                }
                Text("加入书单", color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("已选 ${pickIds.size} 本", color = c.muted, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            }
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                if (booklists.isEmpty()) {
                    Text("还没有书单，在下面新建一个。", color = c.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(vertical = 12.dp))
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listItems(booklists, key = { it.id }) { bl ->
                        val linkedAll = pickIds.all { id -> bl.id in vm.bookCollectionIds(id) }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .bouncyClickable(scaleDown = 0.98f) {
                                    val target = !linkedAll
                                    pickIds.forEach { id ->
                                        val cur = bl.id in vm.bookCollectionIds(id)
                                        if (cur != target) vm.toggleBookInBooklist(id, bl.id)
                                    }
                                }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MetroSquareCheckbox(checked = linkedAll)
                            Spacer(Modifier.width(12.dp))
                            CollectionSwatch(bl, 24.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(bl.name, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        textStyle = TextStyle(color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Medium),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.weight(1f).background(c.surfaceAlt).padding(horizontal = 12.dp, vertical = 11.dp),
                        decorationBox = { inner ->
                            Box {
                                if (newName.isEmpty()) Text("新建书单…", color = c.muted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                inner()
                            }
                        }
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .background(c.accent)
                            .bouncyClickable(scaleDown = 0.96f) {
                                if (newName.isBlank()) { hint = "请输入书单名"; return@bouncyClickable }
                                val item = vm.addBooklist(newName.trim())
                                if (item == null) { hint = "书单名为空或与已有书单重复"; return@bouncyClickable }
                                pickIds.forEach { id ->
                                    if (item.id !in vm.bookCollectionIds(id)) vm.toggleBookInBooklist(id, item.id)
                                }
                                newName = ""
                                hint = null
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp)
                    ) { Text("新建", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
                hint?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, color = Color(0xFFFF6B6B), fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "一本书可以同时放进多个书单，就像一首歌可以出现在多个歌单。",
                    color = c.muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(12.dp))
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .navigationBarsPadding()
                    .height(46.dp)
                    .background(c.accent)
                    .bouncyClickable(scaleDown = 0.98f, onClick = onDone),
                contentAlignment = Alignment.Center
            ) { Text("完成", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
        }
        MetroStatusMessage(
            text = toastText,
            onConsume = onConsumeToast,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 68.dp)
        )
    }
}

private fun formatDate(ts: Long): String {
    if (ts <= 0L) return "未读"
    return SimpleDateFormat("M月d日 HH:mm", Locale.getDefault()).format(Date(ts))
}
