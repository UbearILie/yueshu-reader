package com.latiao.reader.ui.common

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.data.collections.CollectionItem
import com.latiao.reader.data.collections.Wp8Palette
import com.latiao.reader.data.collections.saveCollectionCover
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroPalette
import com.latiao.reader.ui.theme.PressTextButton
import com.latiao.reader.ui.theme.bouncyClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 合集色块 / 封面缩略：有封面显示图片，否则纯色 + 首字（WP8 磁贴） */
@Composable
fun CollectionSwatch(item: CollectionItem, size: Dp = 24.dp) {
    val bitmap = rememberCoverBitmap(item.cover.takeIf { it.isNotBlank() })
    Box(
        modifier = Modifier.size(size).background(MetroPalette.parseHex(item.color)),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else if (item.name.isNotBlank()) {
            Text(
                item.name.trim().take(1),
                color = Color.White,
                fontSize = (size.value * 0.44f).coerceIn(9f, 26f).sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/** 合集编辑弹窗（RSS 分类与书单共用）：名称 / 一句简介 / 封面 / WP8 20 色色块 */
@Composable
fun CollectionEditDialog(
    title: String,
    initial: CollectionItem?,
    onDismiss: () -> Unit,
    onSave: (name: String, note: String, cover: String, color: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = LocalMetroColors.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var note by remember { mutableStateOf(initial?.note ?: "") }
    var cover by remember { mutableStateOf(initial?.cover ?: "") }
    var color by remember { mutableStateOf(initial?.color ?: Wp8Palette.DEFAULT) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) { saveCollectionCover(context, uri) }
                if (saved != null) cover = saved
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("名称") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = note, onValueChange = { note = it },
                    label = { Text("一句简介（可选）") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CollectionSwatch(
                        CollectionItem(id = "preview", kind = "", name = name, cover = cover, color = color),
                        size = 52.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    PressTextButton(onClick = { picker.launch(arrayOf("image/*")) }) { Text("选择封面") }
                    if (cover.isNotBlank()) {
                        PressTextButton(onClick = { cover = "" }) { Text("移除") }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("色块（WP8 标准 20 色）", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                Wp8Palette.COLORS.chunked(10).forEach { rowItems ->
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        rowItems.forEach { entry ->
                            val selected = color.equals(entry.hex, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .size(25.dp)
                                    .background(MetroPalette.parseHex(entry.hex))
                                    .then(if (selected) Modifier.border(2.dp, c.text) else Modifier)
                                    .bouncyClickable { color = entry.hex }
                            )
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                }
            }
        },
        confirmButton = {
            PressTextButton(onClick = {
                if (name.isNotBlank()) onSave(name.trim(), note.trim(), cover, color)
            }) { Text("保存") }
        },
        dismissButton = { PressTextButton(onClick = onDismiss) { Text("取消") } }
    )
}
