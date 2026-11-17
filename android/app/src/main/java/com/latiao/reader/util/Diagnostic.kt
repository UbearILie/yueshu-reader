package com.latiao.reader.util

import android.content.Context
import android.os.Environment
import com.latiao.reader.data.parser.EpubParser
import java.io.File

/**  EPUB 解析诊断：白屏时把最近一步的解析轨迹写到公共 Download，方便真机定位。 */
object Diagnostic {
    fun writeEpubLog(context: Context, tag: String) {
        runCatching {
            val body = buildString {
                append("阅书 Reader · EPUB 解析诊断\n")
                append("时间: ").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())).append('\n')
                append("场景: ").append(tag).append('\n')
                append("版本: ").append(runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrDefault("?")).append('\n')
                append('\n')
                append(EpubParser.takeDiagnostics())
            }
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val file = File(dir, "阅书_EPUB诊断.txt")
            dir?.mkdirs()
            file.writeText(body, Charsets.UTF_8)
            // 同时写一份到私有目录兜底
            File(context.filesDir, "epub_diagnostic.txt").writeText(body, Charsets.UTF_8)
            android.util.Log.i("ReaderDiag", body)
        }
    }
}
