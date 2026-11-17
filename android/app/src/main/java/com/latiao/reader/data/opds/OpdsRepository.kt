package com.latiao.reader.data.opds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.latiao.reader.data.repo.BookRepository
import com.latiao.reader.model.BookType
import com.latiao.reader.util.NotificationHelper
import com.latiao.reader.util.settingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 书源与下载管理。书源序列化后存在 DataStore 的 "opds_sources" 键（与阅读设置同一个
 * 文件但键不冲突）；下载任务通过 downloads StateFlow 暴露给 UI。
 */
class OpdsRepository(
    private val context: Context,
    private val books: BookRepository
) {

    private val client = OpdsClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val templateCache = HashMap<String, String>()
    private val sourcesKey = stringPreferencesKey("opds_sources")

    private val _downloads = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadTask>> = _downloads.asStateFlow()

    val sources: Flow<List<OpdsSource>> = context.settingsDataStore.data.map { prefs ->
        BuiltInSources.LIST + decodeSources(prefs[sourcesKey])
    }

    // -------------------------------------------------------------- 书源管理

    /** UI 使用的四参数版本（模板从 feed 自动发现或由五参数版本显式指定）。 */
    suspend fun addSource(name: String, url: String, user: String, pass: String) {
        addSource(name, url, null, user, pass)
    }

    suspend fun addSource(
        name: String,
        url: String,
        template: String?,
        user: String,
        pass: String
    ) {
        context.settingsDataStore.edit { prefs ->
            val current = decodeSources(prefs[sourcesKey]).toMutableList()
            val source = OpdsSource(
                id = UUID.randomUUID().toString(),
                name = name.ifBlank { url },
                baseUrl = url,
                searchTemplate = template,
                browseUrl = url,
                username = user,
                password = pass,
                builtIn = false
            )
            current.add(source)
            prefs[sourcesKey] = jsonEncodeSources(current)
        }
    }

    suspend fun deleteSource(id: String) {
        context.settingsDataStore.edit { prefs ->
            val current = decodeSources(prefs[sourcesKey]).filter { it.id != id }
            prefs[sourcesKey] = jsonEncodeSources(current)
        }
    }

    // -------------------------------------------------------------- Feed

    private suspend fun parsePage(s: OpdsSource, url: String): OpdsFeed = withContext(Dispatchers.IO) {
        val feed = OpdsParser.parseFeed(client.getText(url, s), url)
        val resolvedNext = feed.nextUrl?.let { client.resolve(s.baseUrl, it) }
        val effective = if (s.searchTemplate == null && feed.searchDescUrl != null) {
            rememberTemplate(s, feed.searchDescUrl!!)
        } else null
        feed.copy(nextUrl = resolvedNext, searchDescUrl = effective ?: feed.searchDescUrl)
    }

    private suspend fun rememberTemplate(s: OpdsSource, href: String): String? {
        templateCache[s.id]?.let { return it }
        return runCatching {
            val xml = client.getText(client.resolve(s.baseUrl, href), s)
            val template = OpdsParser.parseOpenSearch(xml)
            if (template != null) templateCache[s.id] = template
            template
        }.getOrNull()
    }

    suspend fun browse(s: OpdsSource, url: String? = null): OpdsFeed = withContext(Dispatchers.IO) {
        val target = url ?: s.browseUrl ?: s.baseUrl
        parsePage(s, target)
    }

    suspend fun search(s: OpdsSource, q: String, next: String? = null): OpdsFeed =
        withContext(Dispatchers.IO) {
            if (!next.isNullOrBlank()) return@withContext parsePage(s, next)
            val template = s.searchTemplate ?: templateCache[s.id]
            if (template.isNullOrBlank()) {
                browse(s)
            } else {
                val url = client.searchUrl(s.copy(searchTemplate = template), q)
                if (url.isNullOrBlank()) browse(s) else parsePage(s, url)
            }
        }

    suspend fun feedAt(s: OpdsSource, url: String): OpdsFeed = parsePage(s, url)

    suspend fun detail(s: OpdsSource, e: OpdsEntry): OpdsEntry = withContext(Dispatchers.IO) {
        if (e.downloads.isNotEmpty()) return@withContext e
        val href = e.detailUrl ?: return@withContext e
        val feed = runCatching { parsePage(s, client.resolve(s.baseUrl, href)) }.getOrNull()
            ?: return@withContext e
        val found = feed.entries.firstOrNull { it.id == e.id || it.title == e.title }
        val extra = found?.links ?: feed.entries.flatMap { it.links }
        e.copy(links = e.links + extra.filter { extraLink ->
            e.links.none { old -> old.href == extraLink.href && old.rel == extraLink.rel }
        })
    }

    suspend fun fetchCover(e: OpdsEntry): Bitmap? = withContext(Dispatchers.IO) {
        val url = e.coverUrl ?: return@withContext null
        val bytes = client.getBytes(url) ?: return@withContext null
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
    }

    // -------------------------------------------------------------- 下载

    private fun put(task: DownloadTask) {
        _downloads.value = _downloads.value + (task.key to task)
    }

    private fun remove(key: String) {
        _downloads.value = _downloads.value - key
    }

    fun taskOf(url: String): DownloadTask? = _downloads.value[url]

    fun clearFinished() {
        _downloads.value = _downloads.value.filter {
            it.value.status != DownloadStatus.DONE && it.value.status != DownloadStatus.FAILED
        }
    }

    fun resolve(s: OpdsSource, href: String): String = client.resolve(s.baseUrl, href)

    fun extOf(t: BookType): String = when (t) {
        BookType.EPUB -> "epub"
        BookType.PDF -> "pdf"
        BookType.TXT -> "txt"
        BookType.MD -> "md"
    }

    fun safeName(value: String): String {
        val cleaned = Regex("[^\\w\\u4e00-\\u9fa5\\-]+").replace(value, "_").trim('_').take(40)
        return cleaned.ifBlank { "book" }
    }

    fun startDownload(s: OpdsSource, e: OpdsEntry, link: OpdsLink) {
        val type = link.bookType ?: return
        val url = client.resolve(s.baseUrl, link.href)
        val existing = _downloads.value[url]
        if (existing?.status == DownloadStatus.DOWNLOADING || existing?.status == DownloadStatus.QUEUED) {
            return
        }
        put(DownloadTask(url, e.title, DownloadStatus.QUEUED))
        val notifId = NotificationHelper.idFor(url)
        scope.launch {
            val dest = File(context.cacheDir, "${safeName(e.title)}.${extOf(type)}")
            var lastNotify = 0L
            try {
                client.download(url, dest, s) { fraction ->
                    put(DownloadTask(url, e.title, DownloadStatus.DOWNLOADING, fraction))
                    val now = System.currentTimeMillis()
                    if (now - lastNotify > 400) {
                        lastNotify = now
                        NotificationHelper.progress(
                            context, notifId, e.title,
                            if (fraction < 0f) -1 else (fraction * 100).toInt()
                        )
                    }
                }
                put(DownloadTask(url, e.title, DownloadStatus.IMPORTING, 1f))
                val cover = fetchCover(e)
                val book = books.importDownloaded(dest, type, e.title, e.author.ifBlank { null }, cover)
                NotificationHelper.cancel(context, notifId)
                put(
                    DownloadTask(
                        url, e.title, DownloadStatus.DONE, 1f,
                        bookId = book?.id
                    )
                )
            } catch (t: Throwable) {
                NotificationHelper.cancel(context, notifId)
                NotificationHelper.failed(context, notifId, e.title, t.message)
                put(DownloadTask(url, e.title, DownloadStatus.FAILED, message = t.message))
            }
        }
    }

    fun downloadBest(s: OpdsSource, e: OpdsEntry) {
        val key = e.detailUrl?.let { client.resolve(s.baseUrl, it) }
            ?: e.id.ifBlank { e.title }
        if (_downloads.value[key]?.status == DownloadStatus.DOWNLOADING) return
        put(DownloadTask(key, e.title, DownloadStatus.QUEUED))
        scope.launch {
            try {
                val full = if (e.downloads.isEmpty()) detail(s, e) else e
                val link = full.downloads.firstOrNull { it.bookType == BookType.EPUB }
                    ?: full.downloads.firstOrNull()
                    ?: error("没有可下载的格式")
                startDownload(s, full, link)
                remove(key)
            } catch (t: Throwable) {
                put(DownloadTask(key, e.title, DownloadStatus.FAILED, message = t.message))
            }
        }
    }

    // -------------------------------------------------------------- 书源序列化（手写 JSON）

    fun encodeSources(list: List<OpdsSource>): String = jsonEncodeSources(list)

    fun decodeSources(value: String?): List<OpdsSource> {
        if (value.isNullOrBlank()) return emptyList()
        return runCatching {
            parseJsonObjects(value).mapNotNull { obj ->
                val id = obj["id"]?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
                val name = obj["name"].orEmpty()
                val baseUrl = obj["baseUrl"].orEmpty()
                val username = obj["username"].orEmpty()
                val password = obj["password"].orEmpty()
                if (baseUrl.isBlank()) null else OpdsSource(
                    id = id,
                    name = name.ifBlank { baseUrl },
                    baseUrl = baseUrl,
                    username = username,
                    password = password
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun jsonEncodeSources(list: List<OpdsSource>): String = buildString {
        append('[')
        list.filter { !it.builtIn }.forEachIndexed { index, s ->
            if (index > 0) append(',')
            append("{\"id\":").append(jsonQuote(s.id))
            append(",\"name\":").append(jsonQuote(s.name))
            append(",\"baseUrl\":").append(jsonQuote(s.baseUrl))
            append(",\"username\":").append(jsonQuote(s.username))
            append(",\"password\":").append(jsonQuote(s.password))
            append('}')
        }
        append(']')
    }

    private fun jsonQuote(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u%04x".format(ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun readJsonString(src: String, start: Int): Pair<String, Int> {
        var i = start + 1
        val out = StringBuilder()
        while (i < src.length) {
            val ch = src[i++]
            if (ch == '"') return out.toString() to i
            if (ch == '\\' && i < src.length) {
                val escaped = src[i++]
                when (escaped) {
                    '"', '\\', '/' -> out.append(escaped)
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'u' -> {
                        val hex = src.substring(i, minOf(i + 4, src.length))
                        out.append(hex.toInt(16).toChar())
                        i += 4
                    }
                    else -> out.append(escaped)
                }
            } else {
                out.append(ch)
            }
        }
        return out.toString() to i
    }

    private fun parseJsonObjects(src: String): List<Map<String, String>> {
        val result = ArrayList<Map<String, String>>()
        var i = 0
        while (i < src.length) {
            if (src[i] != '{') {
                i++
                continue
            }
            i++
            val obj = HashMap<String, String>()
            var inString = false
            while (i < src.length) {
                val ch = src[i]
                if (ch == '}') {
                    i++
                    break
                }
                if (ch == '"' && !inString) {
                    val (key, afterKey) = readJsonString(src, i)
                    i = afterKey
                    while (i < src.length && src[i] != ':') i++
                    if (i < src.length) i++
                    while (i < src.length && src[i].isWhitespace()) i++
                    if (i < src.length && src[i] == '"') {
                        val (value, afterValue) = readJsonString(src, i)
                        obj[key] = value
                        i = afterValue
                    }
                    inString = false
                } else {
                    if (ch == '\\') i++
                    inString = false
                    i++
                }
            }
            if (obj.isNotEmpty()) result.add(obj)
        }
        return result
    }
}
