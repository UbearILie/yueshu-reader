package com.latiao.reader.data.rss

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URI
import java.net.URL

/** RSS 2.0 / Atom / RDF 解析器（系统 XmlPullParser，无第三方依赖） */
object RssParser {

    fun parse(xml: String, baseUrl: String, feedId: Long = 0L): ParsedFeed {
        var text = xml
        // 去掉 XML 声明前的空白/BOM，避免 XmlPullParser 报错
        text = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        val parser = Xml.newPullParser().apply { setInput(StringReader(text)) }
        var event = parser.eventType
        val stack = ArrayDeque<String>()
        val feedTitle = StringBuilder()
        val feedDesc = StringBuilder()
        var siteUrl = ""
        val articles = mutableListOf<RssArticle>()
        var current: MutableArticle? = null
        var capture: String? = null          // 正在收集的文本字段名
        val captureBuf = StringBuilder()
        var isAtom = false
        var atomContent: String? = null

        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name ?: ""
            when (event) {
                XmlPullParser.START_TAG -> {
                    stack.addLast(tag)
                    val inItem = stack.contains("item") || stack.contains("entry")
                    // Android 的 XmlPullParser 默认不处理命名空间，getName() 会带前缀
                    // （content:encoded / media:content / dc:date）。按本地名匹配才能
                    // 同时吃到带前缀和不带前缀的标签；前缀单独留着判断 media:/itunes:。
                    val hasPrefix = ':' in tag
                    val lname = (if (hasPrefix) tag.substringAfterLast(':') else tag).lowercase()
                    val prefix = if (hasPrefix) tag.substringBefore(':') else ""
                    when {
                        tag.equals("feed", ignoreCase = true) -> isAtom = true
                        tag.equals("item", ignoreCase = true) || tag.equals("entry", ignoreCase = true) -> {
                            current = MutableArticle()
                        }

                        // ---- 头图：media:* / enclosure / itunes:image / Atom link rel=enclosure ----
                        inItem && prefix.equals("media", ignoreCase = true) &&
                                (lname == "content" || lname == "thumbnail" || lname == "image") -> {
                            val u = parser.getAttributeValue(null, "url")
                            if (!u.isNullOrBlank() && current?.image.isNullOrBlank() &&
                                RssImageStore.plausibleHero(u)) {
                                current?.image = u
                            }
                        }
                        inItem && lname == "enclosure" -> {
                            val u = parser.getAttributeValue(null, "url")
                            val type = parser.getAttributeValue(null, "type").orEmpty()
                            if (!u.isNullOrBlank() && current?.image.isNullOrBlank() &&
                                (type.startsWith("image/", ignoreCase = true) || RssImageStore.hasImageExtension(u))) {
                                current?.image = u
                            }
                        }
                        inItem && prefix.equals("itunes", ignoreCase = true) && lname == "image" -> {
                            val u = parser.getAttributeValue(null, "href")
                            if (!u.isNullOrBlank() && current?.image.isNullOrBlank()) current?.image = u
                        }

                        tag.equals("link", ignoreCase = true) && !inItem -> {
                            val href = parser.getAttributeValue(null, "href")
                            if (!href.isNullOrBlank()) siteUrl = abs(baseUrl, href)
                        }
                        tag.equals("link", ignoreCase = true) && inItem -> {
                            val href = parser.getAttributeValue(null, "href")
                            val rel = parser.getAttributeValue(null, "rel") ?: "alternate"
                            val type = parser.getAttributeValue(null, "type").orEmpty()
                            if (rel.equals("enclosure", ignoreCase = true) && !href.isNullOrBlank() &&
                                type.startsWith("image/", ignoreCase = true) && current?.image.isNullOrBlank()) {
                                current?.image = href
                            }
                            if (!href.isNullOrBlank() && (rel == "alternate" || current?.link.isNullOrBlank())) {
                                current?.link = abs(baseUrl, href)
                            }
                        }
                        inItem -> when {
                            lname == "title" -> capture = "title"
                            lname == "guid" || lname == "id" -> capture = "guid"
                            lname == "author" -> capture = "author"
                            lname == "pubdate" || lname == "published" ||
                                    lname == "updated" || lname == "date" -> capture = "date"
                            lname == "description" || lname == "summary" -> capture = "summary"
                            lname == "encoded" || lname == "content" -> {
                                val type = parser.getAttributeValue(null, "type") ?: ""
                                capture = if (type.equals("text", ignoreCase = true)) null else "content"
                                atomContent = null
                            }
                        }
                        !inItem -> when {
                            lname == "title" -> capture = "feedTitle"
                            lname == "description" || lname == "subtitle" -> capture = "feedDesc"
                        }
                    }
                    if (capture != null) captureBuf.setLength(0)
                }
                XmlPullParser.TEXT -> {
                    if (capture != null) captureBuf.append(parser.text)
                }
                XmlPullParser.CDSECT -> {
                    if (capture != null) captureBuf.append(parser.text)
                }
                XmlPullParser.END_TAG -> {
                    when (capture) {
                        "title" -> current?.title = captureBuf.toString().trim()
                        "guid" -> if (current?.guid.isNullOrBlank()) current?.guid = captureBuf.toString().trim()
                        "author" -> if (current?.author.isNullOrBlank()) current?.author = captureBuf.toString().trim()
                        "date" -> if (current?.publishedAt == 0L) current?.publishedAt = parseDate(captureBuf.toString())
                        "summary" -> if (current?.summary.isNullOrBlank()) current?.summary = captureBuf.toString().trim()
                        "content" -> current?.contentHtml = captureBuf.toString()
                        "feedTitle" -> feedTitle.append(captureBuf.toString().trim())
                        "feedDesc" -> feedDesc.append(captureBuf.toString().trim())
                    }
                    capture = null
                    captureBuf.setLength(0)

                    if (tag.equals("item", ignoreCase = true) || tag.equals("entry", ignoreCase = true)) {
                        current?.let { m ->
                            val link = m.link
                            val guid = m.guid.ifBlank { link.ifBlank { m.title } }
                            val html = cleanHtml(m.contentHtml)
                            val text = htmlToText(html)
                            // 头图优先级：feed 里的 media:/enclosure 字段 → 正文首图 → 摘要首图。
                            // 全部转成绝对 URL，否则相对路径在 Compose 里加载不到。
                            val rawImage = when {
                                m.image.isNotBlank() -> m.image
                                else -> RssImageStore.firstImage(html) ?: RssImageStore.firstImage(m.summary)
                            }
                            val image = rawImage
                                ?.let { abs(baseUrl, RssImageStore.decodeEntities(it)) }
                                .orEmpty()
                            articles.add(m.copyTo(feedId, guid, link, html, text, image))
                        }
                        current = null
                    }
                    if (stack.isNotEmpty()) stack.removeLast()
                }
            }
            event = parser.next()
        }

        return ParsedFeed(
            title = feedTitle.toString().ifBlank { "RSS" },
            siteUrl = siteUrl.ifBlank { baseUrl },
            description = feedDesc.toString().trim(),
            articles = articles
        )
    }

    private class MutableArticle(
        var title: String = "", var guid: String = "", var link: String = "",
        var author: String = "", var publishedAt: Long = 0L,
        var summary: String = "", var contentHtml: String = "",
        var image: String = ""
    ) {
        fun copyTo(feedId: Long, guid: String, link: String, html: String, text: String, image: String = "") = RssArticle(
            feedId = feedId, guid = guid, title = title.ifBlank { "(无标题)" }, link = link,
            author = author, publishedAt = publishedAt,
            summary = summary.ifBlank { text.take(200) },
            contentHtml = html, contentText = text,
            imageUrl = image
        )
    }

    private fun abs(base: String, href: String): String = try {
        URL(base).toURI().resolve(URI(href)).toString()
    } catch (e: Exception) { href }

    fun parseDate(s: String): Long {
        val v = s.trim()
        if (v.isBlank()) return 0L
        // 常见 RFC 822 / ISO 8601，用 SimpleDateFormat 覆盖主要格式
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z", "dd MMM yyyy HH:mm:ss Z",
            "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd"
        )
        for (p in patterns) {
            try {
                @Suppress("DEPRECATION")
                val f = java.text.SimpleDateFormat(p, java.util.Locale.US).apply { isLenient = true }
                val t = f.parse(v)?.time ?: 0L
                if (t > 0L) return t
            } catch (_: Exception) { }
        }
        return 0L
    }

    /** 轻量 HTML 清洗：去 script/style/iframe 与 on* 事件、javascript: 链接 */
    fun cleanHtml(html: String): String {
        if (html.isBlank()) return ""
        var s = html.replace(Regex("(?is)<(script|style|iframe|object|embed)[^>]*>.*?</\\1>"), "")
        s = s.replace(Regex("(?is)<\\s*(script|style|iframe|object|embed)[^>]*/?\\s*>"), "")
        s = s.replace(Regex("(?is)\\son[a-z]+\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s>]+)"), "")
        s = s.replace(Regex("(?i)(href|src)\\s*=\\s*(?:\"javascript:[^\"]*\"|'javascript:[^']*'|javascript:[^\\s>]+)"), "")
        return s.trim()
    }

    fun htmlToText(html: String): String = cleanHtml(html)
        .replace(Regex("(?is)<br\\s*/?>"), "\n")
        .replace(Regex("(?is)</p\\s*>"), "\n\n")
        .replace(Regex("(?s)<[^>]+>"), "")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("[ \\t]+"), " ").replace(Regex("\n{3,}"), "\n\n").trim()

    /** 把译文纯文本转成三态展示用的 HTML（原文段 + 译文段） */
    fun buildDualHtml(article: RssArticle, translated: String): String {
        val src = article.contentText.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }
        val dst = translated.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }
        val n = maxOf(src.size, dst.size, 1)
        val sb = StringBuilder("<div class=\"tr-doc\">")
        for (i in 0 until n) {
            sb.append("<div class=\"tr-pair\">")
            sb.append("<div class=\"tr-src\">").append(escapeHtml(src.getOrNull(i) ?: "")).append("</div>")
            sb.append("<div class=\"tr-dst\">").append(escapeHtml(dst.getOrNull(i) ?: "")).append("</div></div>")
        }
        return sb.append("</div>").toString()
    }

    fun escapeHtml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
