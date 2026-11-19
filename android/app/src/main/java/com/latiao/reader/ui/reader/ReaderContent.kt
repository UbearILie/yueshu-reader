package com.latiao.reader.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.latiao.reader.ReaderApplication
import com.latiao.reader.data.parser.PdfDocument
import com.latiao.reader.model.Book
import com.latiao.reader.ui.theme.ReaderPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** 阅读区点击：切换工具栏显隐，且不影响长按选词 */
@Composable
fun Modifier.readerClickable(onClick: () -> Unit): Modifier {
    val interactionSource = remember { MutableInteractionSource() }
    return this.clickable(
        interactionSource = interactionSource,
        indication = null
    ) { onClick() }
}

@Composable
fun EpubImage(book: Book, zipPath: String, modifier: Modifier = Modifier) {
    val app = LocalContext.current.applicationContext as ReaderApplication
    val bitmap by produceState<Bitmap?>(null, zipPath) {
        value = withContext(Dispatchers.IO) { app.repository.loadEpubImage(book, zipPath) }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.FillWidth
        )
    } else {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .aspectRatio(1.4f),
            contentAlignment = Alignment.Center
        ) {
            Text("图片", style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Markdown 引用的本地图片 */
@Composable
fun MdImage(filePath: String?, alt: String, modifier: Modifier = Modifier) {
    val bitmap by produceState<Bitmap?>(null, filePath) {
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(filePath) }.getOrNull()
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = alt,
            modifier = modifier,
            contentScale = ContentScale.FillWidth
        )
    } else {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                alt.ifBlank { "[图片]" },
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
fun PdfReaderContent(
    book: Book,
    listState: LazyListState,
    palette: ReaderPalette,
    scrollPage: Int,
    pageToken: Int,
    onRestored: () -> Unit = {},
    onPageCount: (Int) -> Unit,
    onPageChanged: (Int) -> Unit
) {
    val doc = remember(book.id) { runCatching { PdfDocument(File(book.filePath)) }.getOrNull() }
    val executor = remember(book.id) { Executors.newSingleThreadExecutor() }
    val dispatcher = remember(book.id) { executor.asCoroutineDispatcher() }

    DisposableEffect(doc) { onDispose { doc?.close() } }
    DisposableEffect(executor) { onDispose { executor.shutdown() } }

    if (doc == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("PDF 打开失败", color = palette.text)
        }
        return
    }

    val pageCount = remember(doc) { doc.pageCount }
    LaunchedEffect(pageCount) { onPageCount(pageCount) }

    LaunchedEffect(pageToken) {
        listState.scrollToItem(scrollPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0)))
        // 还原完成前，onPageChanged 收到的 firstVisibleItemIndex=0 是假位置，
        // 由 ViewModel 门闩挡住；这里放行之后才允许把页码写进进度。
        onRestored()
    }

    LaunchedEffect(listState, pageCount) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .debounce(400)
            .collectLatest { onPageChanged(it) }
    }

    val screenWidthPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.toPx().toInt()
    }
    val renderWidth = screenWidthPx.coerceAtMost(1400)

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 32.dp, bottom = 72.dp, start = 8.dp, end = 8.dp)
    ) {
        items(pageCount) { index ->
            val bitmap by produceState<ImageBitmap?>(null, index, renderWidth) {
                value = withContext(dispatcher) {
                    runCatching { doc.renderPage(index, renderWidth)?.asImageBitmap() }.getOrNull()
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!,
                        contentDescription = "第 ${index + 1} 页",
                        modifier = Modifier.fillMaxWidth(),
                        contentScale = ContentScale.FillWidth
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.72f),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
                Text(
                    text = "${index + 1} / $pageCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.muted,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 4.dp)
                )
            }
        }
    }
}
