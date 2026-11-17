package com.latiao.reader.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * RSS 头图加载器（不引入第三方图片库，与 RssClient 一样走 HttpURLConnection）。
 *
 * 用户把 APK 体积上限放宽到 500 MB，所以这里不激进压缩：
 * - 解码按目标宽度 1000px 降采样，用 RGB_565 控制内存；
 * - 内存 LRU 96 张 + 磁盘缓存 600 张（按访问时间淘汰），滑动列表来回不重复下载；
 * - 单张上限 6 MB，超时 10/15 秒，失败不阻塞 UI（降级成 Metro 纯色占位磁贴）。
 */
object RssImageLoader {

    private const val MAX_BYTES = 6 * 1024 * 1024
    private const val MAX_DISK_FILES = 600
    private const val TARGET_WIDTH = 1000

    private val mem = object : LruCache<String, ImageBitmap>(96) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = 1
    }

    private fun diskDir(context: Context) = File(context.applicationContext.cacheDir, "rss_img")

    private fun fileName(url: String): String {
        val md = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        return buildString(32) {
            for (i in 0 until 16) {
                val b = md[i].toInt() and 0xFF
                append("%02x".format(b))
            }
        } + ".img"
    }

    suspend fun load(context: Context, url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        mem.get(url)?.let { return@withContext it }
        val dir = diskDir(context)
        if (!dir.exists()) dir.mkdirs()
        val f = File(dir, fileName(url))
        val bytes = try {
            if (f.exists() && f.length() > 0) {
                f.setLastModified(System.currentTimeMillis())
                f.readBytes()
            } else {
                val downloaded = download(url) ?: return@withContext null
                runCatching { f.writeBytes(downloaded) }
                trimDisk(dir)
                downloaded
            }
        } catch (_: Exception) {
            return@withContext null
        }
        val bitmap = decode(bytes) ?: return@withContext null
        mem.put(url, bitmap)
        bitmap
    }

    private fun download(url: String): ByteArray? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) YueShuReader/1.8")
        conn.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            null
        } else {
            val out = ByteArrayOutputStream()
            var tooLarge = false
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) { tooLarge = true; break }
                    out.write(buf, 0, n)
                }
            }
            conn.disconnect()
            if (tooLarge) null else out.toByteArray().takeIf { it.isNotEmpty() }
        }
    } catch (_: Exception) {
        null
    }

    private fun decode(bytes: ByteArray): ImageBitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > TARGET_WIDTH * 2 && sample < 16) sample *= 2
        val opt = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opt)?.asImageBitmap()
    } catch (_: Exception) {
        null
    }

    private fun trimDisk(dir: File) {
        val files = dir.listFiles() ?: return
        if (files.size <= MAX_DISK_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_DISK_FILES)
            .forEach { runCatching { it.delete() } }
    }

    fun clearCache(context: Context) {
        mem.evictAll()
        runCatching { diskDir(context).listFiles()?.forEach { it.delete() } }
    }
}

/**
 * Metro 化网络图：加载成功就整块裁切铺满，失败/没有头图时降级成纯色磁贴 +
 * 大号分类文字，绝不出现空白或破图占位符（这也是 Windows Phone 磁贴的语义）。
 */
@Composable
fun RemoteImage(
    url: String,
    placeholderColor: Color,
    placeholderLabel: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = url) {
        value = if (url.isBlank()) null else RssImageLoader.load(context, url)
    }
    Box(
        modifier = modifier.background(placeholderColor),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    placeholderLabel.take(2),
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = 2.sp
                )
                Text(
                    "阅书  READER",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp
                )
            }
        }
    }
}
