package com.latiao.reader.data.opds

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream

/** 只用 HttpURLConnection 的轻量 OPDS 客户端；所有网络操作在 Dispatchers.IO。 */
class OpdsClient {

    companion object {
        private const val TIMEOUT = 25_000
        private const val MAX_REDIRECT = 6
        private const val UA = "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 ReaderApp/1.4 OPDS"
    }

    fun authHeader(s: OpdsSource): String? {
        if (s.username.isBlank()) return null
        val token = Base64.encodeToString(
            "${s.username}:${s.password}".toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP
        )
        return "Basic $token"
    }

    private fun open(url: String, auth: String?): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT
        connection.readTimeout = TIMEOUT
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", UA)
        connection.setRequestProperty("Accept", "application/atom+xml,application/xml,text/xml,*/*")
        connection.setRequestProperty("Accept-Encoding", "gzip")
        if (!auth.isNullOrBlank()) connection.setRequestProperty("Authorization", auth)
        return connection
    }

    /** 手动跟随重定向（含 http -> https），最多 MAX_REDIRECT 跳。 */
    fun connectFollow(url: String, s: OpdsSource?): HttpURLConnection {
        var current = url
        var connection: HttpURLConnection? = null
        val auth = s?.let { authHeader(it) }
        repeat(MAX_REDIRECT) {
            connection?.disconnect()
            connection = open(current, auth)
            connection!!.connect()
            val code = connection!!.responseCode
            val location = connection!!.getHeaderField("Location")
            if (code !in 300..399 || location.isNullOrBlank()) return connection!!
            current = resolve(current, location)
        }
        return connection!!
    }

    fun resolve(base: String, href: String): String {
        if (href.startsWith("http://") || href.startsWith("https://") ||
            href.startsWith("data:") || href.startsWith("urn:")
        ) {
            return href
        }
        val normalizedBase = if (base.endsWith("/")) base else "$base/"
        return runCatching { URI(normalizedBase).resolve(href).toString() }
            .getOrDefault("${normalizedBase.trimEnd('/')}/${href.trimStart('/')}")
    }

    fun searchUrl(s: OpdsSource, q: String): String? {
        val template = s.searchTemplate ?: return null
        val encoded = URLEncoder.encode(q, "UTF-8")
        return template.replace("{searchTerms}", encoded)
    }

    private fun bodyStream(connection: HttpURLConnection) =
        if (connection.contentEncoding.equals("gzip", ignoreCase = true)) {
            GZIPInputStream(connection.inputStream)
        } else {
            connection.inputStream
        }

    suspend fun getText(url: String, s: OpdsSource? = null): String = withContext(Dispatchers.IO) {
        val connection = connectFollow(url, s)
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val charsetName = connection.contentType
                ?.substringAfter("charset=", "UTF-8")
                ?.substringBefore(';')
                ?.trim()
                ?.ifEmpty { "UTF-8" } ?: "UTF-8"
            val charset = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)
            bodyStream(connection).use { it.readBytes().toString(charset) }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun getBytes(url: String, s: OpdsSource? = null): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val connection = connectFollow(url, s)
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    connection.disconnect()
                    null
                } else {
                    bodyStream(connection).use { it.readBytes() }.also { connection.disconnect() }
                }
            } catch (t: Throwable) {
                connection.disconnect()
                null
            }
        }.getOrNull()
    }

    suspend fun download(
        url: String,
        dest: File,
        s: OpdsSource? = null,
        onProgress: (Float) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val connection = connectFollow(url, s)
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val total = connection.contentLengthLong
            var written = 0L
            var lastReport = 0L
            val buffer = ByteArray(32 * 1024)
            bodyStream(connection).use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 120) {
                            onProgress(if (total > 0) written.toFloat() / total else -1f)
                            lastReport = now
                        }
                    }
                }
            }
            onProgress(1f)
        } finally {
            connection.disconnect()
        }
    }
}
