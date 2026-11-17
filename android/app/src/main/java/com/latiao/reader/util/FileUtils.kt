package com.latiao.reader.util

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.provider.OpenableColumns
import com.latiao.reader.model.BookType
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

object FileUtils {

    fun booksDir(context: Context): File =
        File(context.filesDir, "books").apply { if (!exists()) mkdirs() }

    fun coversDir(context: Context): File =
        File(context.filesDir, "covers").apply { if (!exists()) mkdirs() }

    fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? =
        runCatching {
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull()

    fun typeOf(name: String?, mime: String?): BookType? {
        val lower = name?.lowercase() ?: ""
        return when {
            lower.endsWith(".epub") -> BookType.EPUB
            lower.endsWith(".pdf") -> BookType.PDF
            lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".mdown") -> BookType.MD
            lower.endsWith(".txt") || lower.endsWith(".text") -> BookType.TXT
            mime == "application/epub+zip" -> BookType.EPUB
            mime == "application/pdf" -> BookType.PDF
            mime == "text/markdown" || mime == "text/x-markdown" -> BookType.MD
            mime?.startsWith("text/") == true -> BookType.TXT
            else -> null
        }
    }

    /** 把用户选择的文件复制到应用私有目录，避免后续被系统回收权限 */
    fun copyToInternal(context: Context, uri: Uri, ext: String): File {
        val dir = booksDir(context)
        val target = File(dir, "${UUID.randomUUID()}.$ext")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output -> input.copyTo(output) }
        } ?: error("无法读取所选文件")
        return target
    }

    fun saveCover(context: Context, bookId: Long, bitmap: Bitmap): String {
        val file = File(coversDir(context), "$bookId.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 92, it) }
        return file.absolutePath
    }

    /** 没有内嵌封面的书（TXT / 部分 PDF），画一张文字封面 */
    fun generateCover(title: String, author: String, type: BookType): Bitmap {
        val w = 360
        val h = 520
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val colors = when (type) {
            BookType.EPUB -> intArrayOf(Color.parseColor("#5C6BC0"), Color.parseColor("#283593"))
            BookType.PDF -> intArrayOf(Color.parseColor("#EF6C00"), Color.parseColor("#B53D00"))
            BookType.TXT -> intArrayOf(Color.parseColor("#26A69A"), Color.parseColor("#00695C"))
            BookType.MD -> intArrayOf(Color.parseColor("#7E57C2"), Color.parseColor("#4527A0"))
        }
        paint.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), colors[0], colors[1], Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        paint.shader = null
        paint.color = Color.argb(40, 255, 255, 255)
        canvas.drawRect(24f, 24f, w - 24f, h - 24f, paint)

        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 34f
        paint.isFakeBoldText = true

        val maxTextWidth = w - 100f
        val lines = wrapText(title, paint, maxTextWidth, maxLines = 5)
        var y = 100f
        for (line in lines) {
            canvas.drawText(line, 50f, y, paint)
            y += 46f
        }

        paint.textSize = 20f
        paint.isFakeBoldText = false
        paint.color = Color.argb(220, 255, 255, 255)
        val sub = author.ifBlank { type.name }
        canvas.drawText(sub.take(18), 50f, (h - 70f), paint)

        paint.textSize = 16f
        paint.color = Color.argb(160, 255, 255, 255)
        canvas.drawText(type.name, 50f, (h - 40f), paint)

        return bmp
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        for (ch in text) {
            if (sb.isNotEmpty() && paint.measureText(sb.toString() + ch) > maxWidth) {
                out.add(sb.toString())
                sb.clear()
                if (out.size >= maxLines) break
            }
            sb.append(ch)
        }
        if (sb.isNotEmpty() && out.size < maxLines) out.add(sb.toString())
        if (out.isEmpty()) out.add(text.take(12))
        val consumed = out.sumOf { it.length }
        if (consumed < text.length && out.isNotEmpty()) {
            val last = out[out.size - 1]
            out[out.size - 1] = last.dropLast(1) + "…"
        }
        return out
    }

    fun deleteQuietly(file: File?) {
        runCatching { file?.delete() }
    }

    fun sizeOf(file: File): String {
        val kb = file.length() / 1024.0
        return if (kb < 1024) String.format("%.0f KB", kb) else String.format("%.1f MB", kb / 1024)
    }
}
