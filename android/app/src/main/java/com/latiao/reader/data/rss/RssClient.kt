package com.latiao.reader.data.rss

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** 通用 HTTP 客户端：RSS 抓取 + 翻译 API POST（无第三方网络库） */
object RssClient {

    data class HttpResponse(val status: Int, val text: String, val contentType: String)

    /**
     * @param method GET / POST
     * @param headers 请求头
     * @param body 请求体（POST JSON）
     */
    suspend fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        timeoutMs: Int = 30000,
        followRedirects: Boolean = true
    ): HttpResponse = withContext(Dispatchers.IO) {
        var current = url
        var redirects = 0
        while (true) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false // 手动跟随，兼容跨协议
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) YueShuReader/1.4")
            conn.setRequestProperty("Accept", "*/*")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", conn.getRequestProperty("Content-Type") ?: "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (followRedirects && code in 300..399 && redirects < 6) {
                val loc = conn.getHeaderField("Location")
                if (!loc.isNullOrBlank()) {
                    conn.disconnect()
                    current = URL(current).toURI().resolve(loc).toString()
                    redirects++
                    continue
                }
            }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = ByteArrayOutputStream().use { out ->
                stream?.use { input ->
                    val buf = ByteArray(8192)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            val ct = conn.contentType ?: ""
            conn.disconnect()
            val charset = charsetFromContentType(ct) ?: detectCharset(bytes)
            return@withContext HttpResponse(code, String(bytes, charset), ct)
        }
        @Suppress("UNREACHABLE_CODE")
        HttpResponse(0, "", "")
    }

    private fun charsetFromContentType(ct: String): java.nio.charset.Charset? {
        val m = Regex("(?i)charset\\s*=\\s*[\"']?([a-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(ct) ?: return null
        return try { java.nio.charset.Charset.forName(m.groupValues[1]) } catch (e: Exception) { null }
    }

    /** BOM → UTF-8 严格 → GBK → ISO-8859-1 */
    fun detectCharset(bytes: ByteArray): java.nio.charset.Charset {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())
            return Charsets.UTF_8
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte())
            return Charsets.UTF_16LE
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
            return Charsets.UTF_16BE
        try {
            java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes))
            return Charsets.UTF_8
        } catch (e: Exception) { }
        try { java.nio.charset.Charset.forName("GBK").newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)); return java.nio.charset.Charset.forName("GBK") }
        catch (e: Exception) { }
        return Charsets.ISO_8859_1
    }
}
