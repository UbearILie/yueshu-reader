package com.latiao.reader.ui.shelf

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.data.collections.CollectionItem
import com.latiao.reader.model.Book
import com.latiao.reader.ui.common.BookCover
import com.latiao.reader.ui.common.CollectionEditDialog
import com.latiao.reader.ui.common.CollectionSwatch
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroChip
import com.latiao.reader.ui.theme.MetroPageHeader
import com.latiao.reader.ui.theme.MetroSquareButton
import com.latiao.reader.ui.theme.PressButton
import com.latiao.reader.ui.theme.PressIconButton
import com.latiao.reader.ui.theme.PressOutlinedButton
import com.latiao.reader.ui.theme.PressTextButton
import com.latiao.reader.ui.theme.bouncyClickable
import com.latiao.reader.ui.theme.bouncyCombinedClickable

/**
 * 书架（v3.0.0）：
 * - 书库收进书架：页眉右上角「书库」磁贴进入（次级页面），底栏只保留 书架 / RSS / 设置；
 * - 顶部书单条：全部藏书 + 书单（与 RSS 分类共用合集模型：封面 / 简介 / 色块 / 排序 / 一书本多书单）；
 * - 长按书可「加入书单…」或「移出书架」。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfScreen(
    vm: ShelfViewModel,
    onOpenBook: (Book) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenBadges: () -> Unit = {},
    onOpenDiscover: () -> Unit = {}
) {
    val books by vm.books.collectAsState()
    val visibleBooks by vm.visibleBooks.collectAsState()
    val booklists by vm.booklists.collectAsState()
    val collectionsState by vm.collectionsState.collectAsState() // 订阅归属变化，触发重组
    val selectedBooklistId by vm.selectedBooklist.collectAsState()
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
    // 书单被删 / 失效时自动回到全部藏书
    LaunchedEffect(booklists, selectedBooklistId) { vm.ensureSelectionValid() }

    val lastRead = books.maxByOrNull { it.lastReadAt }?.takeIf { it.lastReadAt > 0 }
    val selectedBooklist = booklists.firstOrNull { it.id == selectedBooklistId }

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
            MetroPageHeader(
                title = "书架",
                trailing = {
                    MetroSquareButton(
                        icon = Icons.Default.LibraryBooks,
                        contentDescription = "逛书库",
                        onClick = onOpenDiscover
                    )
                    Spacer(Modifier.width(2.dp))
                    MetroSquareButton(
                        icon = Icons.Default.Add,
                        contentDescription = "导入图书",
                        onClick = { launcher.launch(arrayOf("*/*")) }
                    )
                }
            )

            // 书单条（全部藏书 + 各书单 + 新建）
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MetroChip("全部藏书", selectedBooklistId == null) {
                    vm.selectBooklist(null)
                }
                booklists.forEach { bl ->
                    BooklistChip(
                        item = bl,
                        selected = selectedBooklistId == bl.id,
                        onClick = { vm.selectBooklist(if (selectedBooklistId == bl.id) null else bl.id) },
                        onEdit = { editBooklist = bl },
                        onMoveUp = { vm.moveBooklist(bl.id, -1) },
                        onMoveDown = { vm.moveBooklist(bl.id, 1) },
                        onDelete = { deleteBooklist = bl }
                    )
                }
                MetroChip("＋ 书单", false) { showNewBooklist = true }
            }

            // 选中书单时显示封面 / 简介 / 编辑入口
            if (selectedBooklist != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(c.surfaceAlt)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CollectionSwatch(selectedBooklist, 40.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(selectedBooklist.name, style = MaterialTheme.typography.titleSmall, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            selectedBooklist.note.ifBlank { "还没有简介" },
                            style = MaterialTheme.typography.labelSmall,
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    PressTextButton(onClick = { editBooklist = selectedBooklist }) { Text("编辑资料") }
                }
            }

            if (visibleBooks.isEmpty() && !vm.importState.running) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
                        Icon(
                            Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = c.muted
                        )
                        Spacer(Modifier.height(12.dp))
                        if (selectedBooklist != null) {
                            Text("「${selectedBooklist.name}」里还没有书", style = MaterialTheme.typography.titleMedium, color = c.text)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "在书架里长按任意一本书 →「加入书单…」，一本书可以同时放进多个书单",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted
                            )
                        } else {
                            Text("书架还空着", style = MaterialTheme.typography.titleMedium, color = c.text)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "点右上角 ＋ 导入 EPUB / PDF / TXT / MD，或去书库找书",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted
                            )
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                PressButton(onClick = { launcher.launch(arrayOf("*/*")) }) { Text("导入图书") }
                                PressOutlinedButton(onClick = onOpenDiscover) { Text("逛书库") }
                                PressOutlinedButton(onClick = onOpenSettings) { Text("设置") }
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (vm.importState.running) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                "正在导入 ${vm.importState.done}/${vm.importState.total} …",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.accent,
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp)
                            )
                        }
                    }
                    items(visibleBooks, key = { it.id }) { book ->
                        MetroBookCard(
                            book = book,
                            onClick = { onOpenBook(book) },
                            onLongClick = { actionBook = book }
                        )
                    }
                }
            }

            // 勋章入口
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .bouncyClickable(onClick = onOpenBadges)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(28.dp).background(c.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Star, contentDescription = null,
                        tint = c.onAccent, modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("我的勋章", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("阅读里程都记在这儿", color = c.muted, fontSize = 11.sp)
                }
                Text("›", color = c.muted, fontSize = 22.sp)
            }
            Spacer(Modifier.height(8.dp))

            // 继续阅读（只在「全部藏书」显示；书单视图下避免跨书单误导）
            if (lastRead != null && !vm.importState.running && selectedBooklistId == null) {
                MetroContinueCard(book = lastRead, onContinue = { onOpenBook(lastRead) })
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

/** 书单 chip：点击选中；长按或右侧 ⋯ 打开编辑 / 排序 / 删除菜单 */
@Composable
private fun BooklistChip(
    item: CollectionItem,
    selected: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    val c = LocalMetroColors.current
    var menu by remember(item.id) { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .background(if (selected) c.accent else c.surfaceAlt),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .bouncyCombinedClickable(onClick = onClick, onLongClick = { menu = true })
                    .padding(start = 8.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CollectionSwatch(item, 18.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    item.name,
                    color = if (selected) c.onAccent else c.text,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1
                )
            }
            PressIconButton(onClick = { menu = true }, modifier = Modifier.size(30.dp)) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = "书单操作",
                    tint = if (selected) c.onAccent else c.muted,
                    modifier = Modifier.size(16.dp)
                )
            }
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

/** 贴底的「继续阅读」磁贴 */
@Composable
private fun MetroContinueCard(book: Book, onContinue: () -> Unit) {
    val c = LocalMetroColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surfaceAlt)
                .bouncyClickable(onClick = onContinue)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookCover(
                title = book.title,
                coverPath = book.coverPath,
                type = book.type,
                modifier = Modifier
                    .width(44.dp)
                    .aspectRatio(0.68f)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "继续阅读   ·   已读 ${(book.ratio * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.accent,
                    letterSpacing = 1.sp
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    book.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(7.dp))
                Box(Modifier.fillMaxWidth().height(3.dp).background(c.divider)) {
                    Box(
                        Modifier
                            .fillMaxWidth(book.ratio.coerceIn(0f, 1f))
                            .height(3.dp)
                            .background(c.accent)
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            MetroSquareButton(
                icon = Icons.Default.PlayArrow,
                contentDescription = "继续阅读",
                onClick = onContinue,
                active = true,
                size = 42.dp
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MetroBookCard(book: Book, onClick: () -> Unit, onLongClick: () -> Unit) {
    val c = LocalMetroColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surfaceAlt)
            .bouncyCombinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Box(modifier = Modifier.aspectRatio(0.68f)) {
            BookCover(
                title = book.title,
                coverPath = book.coverPath,
                type = book.type,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .background(c.accent)
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Text(
                    book.type.name,
                    color = c.onAccent,
                    fontSize = 9.sp,
                    letterSpacing = 1.sp
                )
            }
        }
        Column(modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp)) {
            Text(
                book.title,
                style = MaterialTheme.typography.labelLarge,
                color = c.text,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(3.dp).background(c.divider)) {
                Box(
                    Modifier
                        .fillMaxWidth(book.ratio.coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(c.accent)
                )
            }
        }
    }
}
