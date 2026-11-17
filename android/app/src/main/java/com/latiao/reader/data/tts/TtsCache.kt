package com.latiao.reader.data.tts

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * TTS 音频文件缓存。
 * key = SHA256(text|voice|mood)，命中不重复合成（不消耗请求）。
 * 超过上限（按 lastModified 最旧）滚动删除。
 */
class TtsCache(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "tts_cache")

    init { if (!dir.exists()) dir.mkdirs() }

    private fun keyOf(text: String, voice: String, mood: String): String {
        val raw = "$text|$voice|$mood"
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun fileOf(key: String) = File(dir, "$key.mp3")

    suspend fun get(text: String, voice: String, mood: String): ByteArray? = withContext(Dispatchers.IO) {
        val f = fileOf(keyOf(text, voice, mood))
        if (f.exists() && f.length() > 500) f.readBytes() else null
    }

    suspend fun put(text: String, voice: String, mood: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val f = fileOf(keyOf(text, voice, mood))
        f.writeBytes(bytes)
        f.setLastModified(System.currentTimeMillis())
    }

    /** 滚动淘汰：超过 limit 删除最旧的文件 */
    suspend fun enforceLimit(limit: Int) = withContext(Dispatchers.IO) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".mp3") }?.toList() ?: return@withContext
        if (files.size <= limit) return@withContext
        files.sortedBy { it.lastModified() }.take(files.size - limit).forEach { it.delete() }
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        dir.listFiles { f -> f.isFile && f.name.endsWith(".mp3") }?.size ?: 0
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        dir.listFiles { f -> f.isFile && f.name.endsWith(".mp3") }?.forEach { it.delete() }
    }

    /** 估算字节数 */
    suspend fun bytes(): Long = withContext(Dispatchers.IO) {
        dir.listFiles { f -> f.isFile && f.name.endsWith(".mp3") }?.sumOf { it.length() } ?: 0L
    }
}
