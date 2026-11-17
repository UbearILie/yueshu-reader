package com.latiao.reader.data.opds

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/** Atom / OPDS feed 解析；按 localName 处理，兼容不同命名空间前缀。 */
object OpdsParser {

    private class EntryBuilder {
        var id: String = ""
        var title: String = ""
        var author: String = ""
        var summary: String = ""
        var content: String = ""
        val links = ArrayList<OpdsLink>()

        fun text(tag: String, raw: String) {
            val value = raw.trim()
            if (value.isEmpty()) return
            when (tag) {
                "id" -> if (id.isEmpty()) id = value
                "title" -> title = if (title.isEmpty()) value else "$title $value"
                "author", "name" -> if (author.isEmpty()) author = value
                "summary" -> if (summary.isEmpty()) summary = value
                "content" -> content = if (content.isEmpty()) value else "$content\n$value"
            }
        }

        fun build(): OpdsEntry? {
            val t = title.trim()
            if (t.isEmpty()) return null
            var authorText = author.trim()
            val contentText = content.trim()
            if (authorText.isEmpty() && contentText.isNotEmpty() &&
                !contentText.contains("\n") && contentText.length <= 80
            ) {
                authorText = contentText
            }
            val summaryText = summary.trim().ifEmpty {
                if (contentText.length > 80 || contentText.contains("\n")) contentText else ""
            }
            return OpdsEntry(id.trim(), t, authorText, summaryText, links)
        }
    }

    private fun parserOf(xml: String): XmlPullParser =
        Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(StringReader(xml.trimStart('\uFEFF')))
        }

    private fun local(parser: XmlPullParser): String = (parser.name ?: "").substringAfterLast(':')

    private fun attribute(parser: XmlPullParser, name: String): String? {
        for (i in 0 until parser.attributeCount) {
            if (parser.getAttributeName(i).equals(name, ignoreCase = true)) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }

    /**
     * @param baseUrl 非空时把 feed/entry 里的相对 href 解析为绝对地址
     */
    fun parseFeed(xml: String, baseUrl: String = ""): OpdsFeed {
        val parser = parserOf(xml)
        val entries = ArrayList<OpdsEntry>()
        var feedTitle = ""
        var nextUrl: String? = null
        var searchDescUrl: String? = null
        var builder: EntryBuilder? = null
        var feedTitleNext = false
        var currentTextTag: String? = null
        val textBuf = StringBuilder()

        fun absolute(href: String?): String? {
            if (href.isNullOrBlank()) return null
            if (baseUrl.isEmpty()) return href
            return try {
                java.net.URI(baseUrl).resolve(href).toString()
            } catch (t: Throwable) {
                href
            }
        }

        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    val name = local(parser)
                    when (name) {
                        "entry" -> builder = EntryBuilder()
                        "title" -> {
                            if (builder == null) feedTitleNext = true
                            currentTextTag = "title"
                            textBuf.setLength(0)
                        }
                        "id", "summary", "content", "author", "name" -> {
                            if (builder != null) {
                                currentTextTag = name
                                textBuf.setLength(0)
                            }
                        }
                        "link" -> {
                            val rel = attribute(parser, "rel")
                            val type = attribute(parser, "type")
                            val href = absolute(attribute(parser, "href"))
                            val title = attribute(parser, "title")
                            if (!href.isNullOrBlank()) {
                                val link = OpdsLink(rel, type, href, title)
                                if (builder != null) {
                                    builder!!.links.add(link)
                                } else {
                                    when {
                                        rel == "next" && nextUrl == null -> nextUrl = href
                                        rel == "search" && (
                                            type?.contains("opensearchdescription", true) == true ||
                                                type == "application/opensearchdescription+xml"
                                            ) -> searchDescUrl = href
                                    }
                                }
                            }
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (currentTextTag != null) {
                    textBuf.append(parser.text)
                }
                XmlPullParser.END_TAG -> {
                    val name = local(parser)
                    when (name) {
                        "title" -> {
                            val value = textBuf.toString().trim()
                            if (feedTitleNext && feedTitle.isEmpty()) feedTitle = value
                            builder?.text("title", value)
                            feedTitleNext = false
                        }
                        "entry" -> builder?.build()?.let { entries.add(it) }
                        "id", "summary", "content", "author", "name" ->
                            builder?.text(name, textBuf.toString())
                    }
                    if (name == "title" || name == "id" || name == "summary" ||
                        name == "content" || name == "author" || name == "name"
                    ) {
                        currentTextTag = null
                    }
                }
            }
            parser.next()
        }
        if (builder != null) builder!!.build()?.let { entries.add(it) }
        return OpdsFeed(feedTitle.ifBlank { "书库" }, entries, nextUrl, searchDescUrl)
    }

    /** OpenSearchDescription 里的 atom/xml 模板，找不到返回 null。 */
    fun parseOpenSearch(xml: String): String? = runCatching {
        val parser = parserOf(xml)
        var template: String? = null
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && local(parser) == "Url") {
                val type = attribute(parser, "type").orEmpty()
                val value = attribute(parser, "template")
                if (!value.isNullOrBlank() && template == null &&
                    (type.contains("atom", true) || type.contains("xml", true))
                ) {
                    template = value
                }
            }
            parser.next()
        }
        template
    }.getOrNull()
}
