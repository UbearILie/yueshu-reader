package com.latiao.reader.data.rss

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.net.URI
import java.net.URL

/**
 * RSS 头图地址独立轻量存储。
 *
 * 铁律：DbBackup.resetIfVersionMismatch 会在 Room 版本变化时删掉整个 rss_reader.db，
 * 所以头图 URL **绝不能**加进 RssArticleEntity（那会升 schema / 删库，丢订阅与译文）。
 * 这里用应用私有目录下的一份 JSON 存「feedId|guid → 图片 URL」，与 Room 完全解耦。
 *
 * 另外提供运行时兜底：老版本抓下来的文章没有这份映射，也能从已存的
 * contentHtml / summary 里正则取出第一张 <img>，因此升级后无需重新刷新就能显示头图。
 */
class RssImageStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, "rss_images.json")
    private val map = LinkedHashMap<String, String>()
    private val lock = Any()

    init {
        runCatching {
            if (file.exists() && file.length() > 0) {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val pair = arr.optJSONArray(i) ?: continue
                    val k = pair.optString(0, "")
                    val v = pair.optString(1, "")
                    if (k.isNotBlank() && v.isNotBlank()) map[k] = v
                }
            }
        }
    }

    private fun key(feedId: Long, guid: String) = "$feedId|$guid"

    fun put(feedId: Long, guid: String, url: String) {
        if (guid.isBlank() || url.isBlank()) return
        synchronized(lock) { map[key(feedId, guid)] = url }
    }

    /** 一次刷新结束后落盘；只在后台协程里调用 */
    fun flush() {
        synchronized(lock) {
            // 保序淘汰：LinkedHashMap 头部是最早写入的
            while (map.size > MAX_ENTRIES) {
                val oldest = map.keys.firstOrNull() ?: break
                map.remove(oldest)
            }
            val arr = JSONArray()
            map.forEach { (k, v) -> arr.put(JSONArray().put(k).put(v)) }
            runCatching { file.writeText(arr.toString(), Charsets.UTF_8) }
        }
    }

    fun get(feedId: Long, guid: String): String = synchronized(lock) {
        map[key(feedId, guid)].orEmpty()
    }

    /** 把头图注入领域模型（Room 实体不动） */
    fun decorate(article: RssArticle): RssArticle =
        article.copy(imageUrl = resolve(article))

    /** 优先取独立存储，其次从已存的 HTML 里兜底提取 */
    fun resolve(article: RssArticle): String {
        val stored = get(article.feedId, article.guid)
        if (stored.isNotBlank()) return stored
        val raw = firstImage(article.contentHtml) ?: firstImage(article.summary) ?: return ""
        return absolutize(article.link, raw)
    }

    fun clearForFeed(feedId: Long) {
        synchronized(lock) {
            map.keys.removeAll { it.startsWith("$feedId|") }
        }
    }

    companion object {
        private const val MAX_ENTRIES = 3000

        private val IMG_SRC = Regex(
            "(?is)<img\\b[^>]*?\\b(?:src|data-src|data-original|data-lazy-src)\\s*=\\s*([\"'])(.*?)\\1"
        )
        private val SRCSET = Regex("(?is)<img\\b[^>]*?\\bsrcset\\s*=\\s*([\"'])(.*?)\\1")
        private val OG_IMAGE = Regex(
            "(?is)<meta\\b[^>]*?(?:property|name)\\s*=\\s*[\"']og:image[\"'][^>]*?\\bcontent\\s*=\\s*([\"'])(.*?)\\1"
        )
        private val IMAGE_EXT = Regex("(?i)\\.(jpe?g|png|webp|gif|bmp|avif)(\\?|#|$)")

        /** URL 是否带明确的图片后缀（enclosure 没写 type 时用来避免把 mp3 当头图） */
        fun hasImageExtension(u: String): Boolean = IMAGE_EXT.containsMatchIn(decodeEntities(u))

        /** 从一段 HTML 里找第一张像样的图；供解析器与兜底共用 */
        fun firstImage(html: String?): String? {
            if (html.isNullOrBlank()) return null
            // 逐个尝试而**不是只取第一个 <img>**：NPR 之类会在正文开头放
            // <img src='undefined'> 懒加载占位，后面跟追踪像素，再后面才是真图。
            for (m in IMG_SRC.findAll(html)) {
                val u = decodeEntities(m.groupValues.getOrElse(2) { "" }.trim())
                if (looksLikeImage(u)) return u
            }
            for (m in SRCSET.findAll(html)) {
                val first = m.groupValues.getOrElse(2) { "" }
                    .split(',').firstOrNull()?.trim()?.substringBefore(' ').orEmpty()
                val u = decodeEntities(first)
                if (looksLikeImage(u)) return u
            }
            for (m in OG_IMAGE.findAll(html)) {
                val u = decodeEntities(m.groupValues.getOrElse(2) { "" }.trim())
                if (looksLikeImage(u)) return u
            }
            return null
        }

        fun looksLikeImage(u: String): Boolean {
            if (u.length < 8) return false
            val l = u.lowercase()
            if (l.startsWith("data:") || l.startsWith("javascript:")) return false
            // 懒加载占位值
            if (l in setOf("undefined", "null", "none", "about:blank", "#", "false", "true")) return false
            // 既不是绝对 / 相对路径，也没有后缀，基本可以判定不是图片地址
            if (!l.contains("/") && !l.contains(".")) return false
            val bad = listOf(
                "1x1", "pixel", "spacer.gif", "blank.gif", "transparent.gif",
                "doubleclick", "beacon", "avatar", "icon", "logo", "emoji", "gravatar"
            )
            return !bad.any { l.contains(it) }
        }

        fun absolutize(base: String, href: String): String {
            val u = decodeEntities(href.trim())
            if (u.startsWith("http://", true) || u.startsWith("https://", true)) return u
            if (base.isBlank()) return u
            return runCatching {
                URL(base).toURI().resolve(URI(u.replace(" ", "%20"))).toString()
            }.getOrDefault(u)
        }

        fun decodeEntities(s: String): String = s
            .replace("&amp;", "&", ignoreCase = true)
            .replace("&#38;", "&")
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&#39;", "'")
            .replace("&apos;", "'", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)

        /** 给解析器用：media:content / enclosure 是否值得当头图 */
        fun plausibleHero(u: String): Boolean = looksLikeImage(u)
    }
}
