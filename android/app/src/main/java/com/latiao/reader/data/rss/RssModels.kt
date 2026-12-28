package com.latiao.reader.data.rss

/**
 * RSS 订阅源（领域模型）
 */
data class RssFeed(
    val id: Long = 0L,
    val title: String,
    val url: String,
    val siteUrl: String = "",
    val description: String = "",
    val enabled: Boolean = true,
    val addedAt: Long = System.currentTimeMillis(),
    val lastFetchedAt: Long = 0L,
    val lastError: String = "",
    /** 分类名（来自 RssCategoryStore，不落 Room 表）；空串或「未分类」表示未归类 */
    val category: String = RssCatalog.UNCATEGORIZED,
    /** 推荐源（来自 RssCategoryStore，不落 Room 表）；推荐源文章优先出现在头条 */
    val recommended: Boolean = false
)

/**
 * RSS 文章（领域模型）
 */
data class RssArticle(
    val id: Long = 0L,
    val feedId: Long = 0L,
    val guid: String = "",
    val title: String,
    val link: String = "",
    val author: String = "",
    val publishedAt: Long = 0L,
    val summary: String = "",
    val contentHtml: String = "",
    val contentText: String = "",
    val translatedText: String = "",
    val translatedAt: Long = 0L,
    val fetchAt: Long = System.currentTimeMillis(),
    val read: Boolean = false,
    val starred: Boolean = false,
    /** original | translated | dual */
    val translateMode: String = "original",
    /**
     * 头图地址。**只存在于领域模型，Room 实体里没有这一列**：
     * 由 RssImageStore 在读取时注入，绝不升 RssDatabase 版本（会删库）。
     * 必须保持在字段末尾，这样 RssArticleEntity.toModel() 的 16 个位置参数仍然对得上。
     */
    val imageUrl: String = ""
)

/** 解析出来的 feed（未入库） */
data class ParsedFeed(
    val title: String,
    val siteUrl: String,
    val description: String,
    val articles: List<RssArticle>
)

/** 翻译展示模式 */
enum class TranslateMode { ORIGINAL, TRANSLATED, DUAL }

data class TranslateConfig(
    val enabled: Boolean = false,
    val apiBase: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini",
    val targetLang: String = "简体中文",
    val temperature: Float = 0.2f,
    val cacheLimit: Int = 500
) {
    val configured: Boolean get() = apiKey.isNotBlank() && apiBase.isNotBlank() && model.isNotBlank()
}
