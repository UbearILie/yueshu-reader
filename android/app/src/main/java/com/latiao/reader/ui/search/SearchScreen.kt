package com.latiao.reader.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.ReaderApplication
import com.latiao.reader.model.Book
import com.latiao.reader.model.BookType
import com.latiao.reader.data.rss.RssArticle
import com.latiao.reader.ui.common.BookCover
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.bouncyClickable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * WP 式全屏搜索页（v3.3 · D3）：压栈二级页，右滑进、返回滑出。
 * 覆盖藏书（书名/作者）与 RSS 文章（标题/摘要）两类结果，点击各自打开。
 */
@Composable
fun SearchScreen(
    app: ReaderApplication,
    onBack: () -> Unit,
    onOpenBook: (Book) -> Unit,
    onOpenArticle: (RssArticle) -> Unit
) {
    val c = LocalMetroColors.current
    val books by app.repository.books.collectAsState(initial = emptyList())
    val articles by app.rss.articles(0L).collectAsState(initial = emptyList())

    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }

    BackHandler { onBack() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val q = query.trim()
    val bookHits = remember(books, q) {
        if (q.isEmpty()) emptyList()
        else books.filter {
            it.title.contains(q, ignoreCase = true) || it.author.contains(q, ignoreCase = true)
        }
    }
    val articleHits = remember(articles, q) {
        if (q.isEmpty()) emptyList()
        else articles.filter {
            it.title.contains(q, ignoreCase = true) || it.summary.contains(q, ignoreCase = true)
        }
    }

    Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 8.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(44.dp).bouncyClickable(scaleDown = 0.94f, onClick = onBack),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = c.text) }
            Row(
                Modifier.weight(1f).height(40.dp).background(c.surfaceAlt).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Search, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f).focusRequester(focusRequester),
                    textStyle = TextStyle(color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Normal),
                    singleLine = true,
                    cursorBrush = SolidColor(c.accent),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text("搜索藏书与文章", color = c.muted, fontSize = 15.sp)
                            }
                            inner()
                        }
                    }
                )
                if (query.isNotEmpty()) {
                    Box(
                        Modifier.size(28.dp).bouncyClickable(scaleDown = 0.92f) { query = "" },
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Close, contentDescription = "清空", tint = c.muted, modifier = Modifier.size(16.dp)) }
                }
            }
        }

        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (q.isEmpty()) {
                item {
                    Text("输入书名、作者或文章标题开始搜索", color = c.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
                }
            } else if (bookHits.isEmpty() && articleHits.isEmpty()) {
                item {
                    Text("没有找到与「$q」相关的内容", color = c.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
                }
            } else {
                if (bookHits.isNotEmpty()) {
                    item { ResultHead("藏书 · ${bookHits.size}") }
                    items(bookHits, key = { "b-${it.id}" }) { book ->
                        BookRow(book, onClick = { onOpenBook(book) })
                    }
                }
                if (articleHits.isNotEmpty()) {
                    item { ResultHead("文章 · ${articleHits.size}") }
                    items(articleHits, key = { "a-${it.id}" }) { a ->
                        ArticleRow(a, onClick = { onOpenArticle(a) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultHead(text: String) {
    val c = LocalMetroColors.current
    Text(text, color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
}

@Composable
private fun BookRow(book: Book, onClick: () -> Unit) {
    val c = LocalMetroColors.current
    Row(
        Modifier.fillMaxWidth().bouncyClickable(scaleDown = 0.99f, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BookCover(
            title = book.title,
            coverPath = book.coverPath.takeIf { book.hasRealCover },
            type = book.type,
            modifier = Modifier.size(width = 44.dp, height = 60.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(book.title, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                "${book.author.ifBlank { "未知作者" }} · ${book.type.name}",
                color = c.muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ArticleRow(a: RssArticle, onClick: () -> Unit) {
    val c = LocalMetroColors.current
    Row(
        Modifier.fillMaxWidth().bouncyClickable(scaleDown = 0.99f, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(a.title, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(fmt(a.publishedAt), color = c.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

private val dateFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
private fun fmt(ts: Long): String = if (ts > 0) dateFmt.format(Date(ts)) else ""
