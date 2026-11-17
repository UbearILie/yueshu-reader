package com.latiao.reader.data.opds

import com.latiao.reader.model.BookType

/** 一个 OPDS 书源。用户名/密码可空字符串；内置源不允许在 UI 里删除。 */
data class OpdsSource(
    val id: String,
    val name: String,
    val baseUrl: String,
    val searchTemplate: String? = null,
    val browseUrl: String? = null,
    val username: String = "",
    val password: String = "",
    val builtIn: Boolean = false
)

/** OPDS <link>。bookType 由 media-type 推断，供「选择格式下载」使用。 */
data class OpdsLink(
    val rel: String? = null,
    val type: String? = null,
    val href: String,
    val title: String? = null
) {
    val bookType: BookType?
        get() {
            val t = type ?: return null
            return when {
                t.contains("epub+zip", ignoreCase = true) -> BookType.EPUB
                t.contains("pdf", ignoreCase = true) -> BookType.PDF
                t == "text/markdown" || t == "text/x-markdown" -> BookType.MD
                t.startsWith("text/plain", ignoreCase = true) -> BookType.TXT
                else -> null
            }
        }

    val isAcquisition: Boolean
        get() = rel?.startsWith("http://opds-spec.org/acquisition", ignoreCase = true) == true ||
            rel?.startsWith("http://opds-spec.org/acquisition/", ignoreCase = true) == true

    val isCatalog: Boolean
        get() = type?.contains("opds-catalog", ignoreCase = true) == true ||
            type?.contains("atom+xml", ignoreCase = true) == true ||
            rel == "subsection" || rel == "http://opds-spec.org/subsection"

    val isImage: Boolean
        get() = rel == "http://opds-spec.org/image" || rel == "http://opds-spec.org/image/thumbnail"

    val isThumbnail: Boolean
        get() = rel == "http://opds-spec.org/image/thumbnail"
}

/** 一条书目 / 分类条目。coverUrl / detailUrl / downloads 均由 links 推导。 */
data class OpdsEntry(
    val id: String,
    val title: String,
    val author: String = "",
    val summary: String = "",
    val links: List<OpdsLink> = emptyList()
) {
    val coverUrl: String?
        get() = links.firstOrNull { it.isThumbnail }?.href?.takeIf { it.isNotBlank() }
            ?: links.firstOrNull { it.isImage }?.href

    val detailUrl: String?
        get() = links.firstOrNull { it.isCatalog && it.rel == "subsection" }?.href
            ?: links.firstOrNull {
                it.isCatalog && it.rel?.startsWith("http://opds-spec.org", ignoreCase = true) == true
            }?.href

    val downloads: List<OpdsLink>
        get() = links.filter { it.isAcquisition && it.bookType != null }
}

/** 一页 feed。 */
data class OpdsFeed(
    val title: String = "",
    val entries: List<OpdsEntry> = emptyList(),
    val nextUrl: String? = null,
    val searchDescUrl: String? = null
)

enum class DownloadStatus { QUEUED, DOWNLOADING, IMPORTING, DONE, FAILED }

data class DownloadTask(
    val key: String,
    val title: String,
    val status: DownloadStatus,
    val progress: Float = 0f,
    val message: String? = null,
    val bookId: Long? = null
)

object BuiltInSources {
    val GUTENBERG = OpdsSource(
        id = "gutenberg",
        name = "古登堡计划",
        baseUrl = "https://www.gutenberg.org/",
        searchTemplate = "https://www.gutenberg.org/ebooks/search.opds/?query={searchTerms}",
        browseUrl = "https://www.gutenberg.org/ebooks/search.opds/",
        username = "",
        password = "",
        builtIn = true
    )

    val LIST: List<OpdsSource> = listOf(GUTENBERG)
}
