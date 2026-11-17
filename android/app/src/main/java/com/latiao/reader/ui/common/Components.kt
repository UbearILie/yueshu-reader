package com.latiao.reader.ui.common

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.model.BookType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun rememberCoverBitmap(path: String?): ImageBitmap? {
    return produceState<ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (path.isNullOrBlank()) null
                else BitmapFactory.decodeFile(path)?.asImageBitmap()
            }.getOrNull()
        }
    }.value
}

@Composable
fun BookCover(
    title: String,
    coverPath: String?,
    type: BookType,
    modifier: Modifier = Modifier
) {
    val bitmap = rememberCoverBitmap(coverPath)
    // Metro：没有封面时是一块纯色磁贴，不再用渐变（渐变属于拟物，不是 Metro 语汇）
    val color = when (type) {
        BookType.EPUB -> Color(0xFF283593)
        BookType.PDF -> Color(0xFFB53D00)
        BookType.TXT -> Color(0xFF00695C)
        BookType.MD -> Color(0xFF4527A0)
    }
    Box(
        modifier = modifier.background(color),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                text = title.take(8),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Composable
fun FormatTag(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = Color.White,
        modifier = modifier
            .background(color = Color(0x66000000))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}
