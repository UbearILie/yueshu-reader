package com.latiao.reader.ui.shelf
import com.latiao.reader.ui.theme.bouncyClickable
import com.latiao.reader.ui.theme.bouncyCombinedClickable
import com.latiao.reader.ui.theme.PressButton
import com.latiao.reader.ui.theme.PressOutlinedButton
import com.latiao.reader.ui.theme.PressTextButton

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.model.Book
import com.latiao.reader.ui.common.BookCover
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroPageHeader
import com.latiao.reader.ui.theme.MetroSquareButton

/**
 * 书架（v1.8.0 Metro 单手操作改版）：
 * - 顶部导航入口全部撤掉，只留 Metro Pivot 页眉 + 一个方形导入磁贴；
 * - 「继续阅读」从列表首项改成**固定在列表下方、紧贴底栏**的整行磁贴，
 *   这是竖屏单手时拇指最舒服的位置，不用再滚到顶部找；
 * - 书封网格改成 2dp 硬缝 + 直角纯色块，去掉圆角与阴影。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfScreen(
    vm: ShelfViewModel,
    onOpenBook: (Book) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenBadges: () -> Unit = {}
) {
    val books by vm.books.collectAsState()
    val c = LocalMetroColors.current
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<Book?>(null) }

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

    // 最近读过的那本（不依赖列表顺序）
    val lastRead = books.maxByOrNull { it.lastReadAt }?.takeIf { it.lastReadAt > 0 }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 顶栏页眉自己处理状态栏，底栏在 AppNav 层，这里不让 Scaffold 再吃一次 insets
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
                        icon = Icons.Default.Add,
                        contentDescription = "导入图书",
                        onClick = { launcher.launch(arrayOf("*/*")) }
                    )
                }
            )

            if (books.isEmpty() && !vm.importState.running) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = c.muted
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("书架还空着", style = MaterialTheme.typography.titleMedium, color = c.text)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "点右上角 ＋ 导入 EPUB / PDF / TXT / MD",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            PressButton(onClick = { launcher.launch(arrayOf("*/*")) }) { Text("导入图书") }
                            PressOutlinedButton(onClick = onOpenSettings) { Text("设置") }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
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
                    items(books, key = { it.id }) { book ->
                        MetroBookCard(
                            book = book,
                            onClick = { onOpenBook(book) },
                            onLongClick = { pendingDelete = book }
                        )
                    }
                }
            }

            // 勋章入口：Metro 硬缝 + 强调色方块，点击进入勋章墙
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .bouncyClickable(onClick = onOpenBadges)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(28.dp).background(c.accent),
                    contentAlignment = androidx.compose.ui.Alignment.Center
                ) {
                    androidx.compose.material3.Icon(
                        Icons.Default.Star, contentDescription = null,
                        tint = c.onAccent, modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("我的勋章", color = c.text, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Text(
                        "阅读里程都记在这儿",
                        color = c.muted, fontSize = 11.sp
                    )
                }
                Text("›", color = c.muted, fontSize = 22.sp)
            }
            Spacer(Modifier.height(8.dp))

            // 固定在底栏正上方：最近阅读，整行可点，单手直达
            if (lastRead != null && !vm.importState.running) {
                MetroContinueCard(book = lastRead, onContinue = { onOpenBook(lastRead) })
            }
        }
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
                }) { Text("删除") }
            },
            dismissButton = { PressTextButton(onClick = { pendingDelete = null }) { Text("取消") } }
        )
    }
}

/** 贴底的「继续阅读」磁贴：Metro 纯色块 + 硬进度条，无圆角无阴影 */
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
            // 格式标签：直角实底色块，替代原来的半透明圆角小标签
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
