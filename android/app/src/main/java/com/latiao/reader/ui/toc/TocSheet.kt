package com.latiao.reader.ui.toc
import com.latiao.reader.ui.theme.bouncyClickable
import com.latiao.reader.ui.theme.PressButton

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.latiao.reader.model.BookType
import com.latiao.reader.model.TocEntry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TocSheet(
    toc: List<TocEntry>,
    chapterCount: Int,
    pageCount: Int,
    bookType: BookType?,
    currentChapter: Int,
    currentPage: Int,
    onSelect: (TocEntry) -> Unit,
    onJumpPage: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            Text("目录", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))

            if (bookType == BookType.PDF) {
                PdfJumpRow(pageCount = pageCount, currentPage = currentPage, onJumpPage = onJumpPage)
                Spacer(Modifier.height(12.dp))
                Text(
                    "PDF 由系统渲染器绘制，无法读取内置书签大纲，可按页码跳转。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                return@Column
            }

            if (toc.isEmpty()) {
                Text(
                    if (bookType == BookType.TXT) "未识别到章节标题，可按位置浏览" else "本书没有提供目录，按章节顺序浏览",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    itemsIndexed((0 until chapterCount.coerceAtLeast(1)).toList()) { _, index ->
                        TocRow(
                            label = "第 ${index + 1} 章",
                            level = 0,
                            selected = index == currentChapter,
                            onClick = { onSelect(TocEntry("第 ${index + 1} 章", "", index)) }
                        )
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(toc) { entry ->
                        TocRow(
                            label = entry.label,
                            level = entry.level,
                            selected = entry.chapterIndex == currentChapter,
                            onClick = { onSelect(entry) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun TocRow(
    label: String,
    level: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .bouncyClickable(onClick = onClick)
            .padding(horizontal = (8 + level * 16).dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun PdfJumpRow(pageCount: Int, currentPage: Int, onJumpPage: (Int) -> Unit) {
    var text by remember { mutableStateOf((currentPage + 1).toString()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.filter { c -> c.isDigit() } },
            label = { Text("页码") },
            modifier = Modifier.width(120.dp),
            singleLine = true
        )
        Spacer(Modifier.width(12.dp))
        PressButton(
            onClick = {
                val page = (text.toIntOrNull() ?: 1) - 1
                onJumpPage(page.coerceIn(0, (pageCount - 1).coerceAtLeast(0)))
            }
        ) { Text("跳转") }
        Spacer(Modifier.width(12.dp))
        Text(
            "共 ${pageCount.coerceAtLeast(1)} 页",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
