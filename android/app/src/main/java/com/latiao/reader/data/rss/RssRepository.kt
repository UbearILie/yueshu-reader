package com.latiao.reader.data.rss

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** 单次刷新结果 */
data class RefreshResult(
    val feedId: Long,
    val ok: Boolean,
    val count: Int = 0,
    val error: String = ""
)

/**
 * RSS 订阅源与文章的仓库层。
 * - 订阅源 / 文章以 Flow 暴露，数据库变更后 UI 自动刷新；
 * - 刷新 = 抓取 + 解析 + 按 (feedId, guid) 去重 upsert；
 * - 文章标题 / 阅读状态 / 展示模式的更新都收敛在这里。
 */
class RssRepository(
    private val db: RssDatabase,
    val catalog: RssCategoryStore,
    val images: RssImageStore
) {

    private val dao = db.rssDao()

    /** 订阅源 Flow 与分类/推荐存储重组：分类或推荐一改动，UI 立即拿到最新列表 */
    val feeds: Flow<List<RssFeed>> = combine(dao.feedsFlow(), catalog.state) { list, _ ->
        list.map {
            it.toModel(
                category = catalog.categoryOf(it.url),
                recommended = catalog.isRecommended(it.url)
            )
        }
    }

    /** 分类列表（内置 + 自定义）随存储变化 */
    val categories: Flow<List<String>> = catalog.state.map { catalog.categories() }

    /** feedId = 0 表示全部源；头图 URL 由独立轻量存储注入，Room 表不加列 */
    fun articles(feedId: Long = 0L): Flow<List<RssArticle>> =
        dao.articlesFlow(feedId).map { list -> list.map { images.decorate(it.toModel()) } }

    suspend fun feed(id: Long): RssFeed? = dao.feed(id)?.toModel()
    suspend fun article(id: Long): RssArticle? = dao.article(id)?.let { images.decorate(it.toModel()) }
    fun articleFlow(id: Long): Flow<RssArticle?> =
        dao.articleFlow(id).map { it?.let { e -> images.decorate(e.toModel()) } }

    /** 添加订阅源；标题留空时用域名占位，刷新后由 feed 自身标题补全 */
    suspend fun addFeed(title: String, url: String, category: String = RssCatalog.UNCATEGORIZED): Long {
        val u = url.trim()
        require(u.startsWith("http://") || u.startsWith("https://")) { "地址要以 http:// 或 https:// 开头" }
        val name = title.trim().ifBlank { hostOf(u) }
        val id = dao.insertFeed(RssFeed(title = name, url = u).toEntity())
        catalog.assign(u, category)
        return id
    }

    suspend fun setFeedCategory(id: Long, category: String) {
        val e = dao.feed(id) ?: return
        catalog.assign(e.url, category)
    }

    suspend fun setFeedRecommended(id: Long, on: Boolean) {
        val e = dao.feed(id) ?: return
        catalog.setRecommended(e.url, on)
    }

    suspend fun deleteFeed(id: Long) {
        dao.feed(id)?.let { catalog.clearFor(it.url) }
        images.clearForFeed(id)
        images.flush()
        dao.deleteArticlesOfFeed(id)
        dao.deleteFeed(id)
    }

    /**
     * 幂等补齐内置优质订阅源。
     * - 按 URL 判重，只插入「从未 seed 过的版本里新增的源」；
     * - 已存在的源只补分类映射（且不覆盖用户手动改过的归类）；
     * - seed 完成后写版本号，用户删掉的默认源不会被重新加回来。
     */
    suspend fun seedDefaults(): Int {
        val seeded = catalog.seededVersion()
        if (seeded >= RssCatalog.DEFAULTS_VERSION) {
            // 仍补一次分类映射，覆盖「升级前已装、但分类文件被清掉」的情况
            RssCatalog.DEFAULT_FEEDS.forEach { catalog.assignIfAbsent(it.url, it.category) }
            return 0
        }
        val existing = dao.feeds().map { it.url.trim() }.toHashSet()
        var added = 0
        RssCatalog.DEFAULT_FEEDS.forEach { d ->
            catalog.assignIfAbsent(d.url, d.category)
            if (d.since > seeded && d.url.trim() !in existing) {
                dao.insertFeed(
                    RssFeed(title = d.title, url = d.url, siteUrl = d.siteUrl).toEntity()
                )
                existing.add(d.url.trim())
                added++
            }
        }
        catalog.markSeeded(RssCatalog.DEFAULTS_VERSION)
        return added
    }

    suspend fun setFeedEnabled(id: Long, enabled: Boolean) {
        dao.feed(id)?.copy(enabled = enabled)?.let { dao.updateFeed(it) }
    }

    /** 刷新单个源：抓取 → 解析 → upsert → 更新源元信息 */
    suspend fun refreshFeed(feed: RssFeed): RefreshResult = runCatching {
        val res = RssClient.request(feed.url, timeoutMs = 20000)
        if (res.status !in 200..299) throw IllegalStateException("HTTP ${res.status}")
        val parsed = RssParser.parse(res.text, feed.url, feed.id)

        val finalTitle = if (feed.title.isBlank() || feed.title == "RSS" || feed.title == hostOf(feed.url))
            parsed.title
        else
            feed.title
        val updated = feed.copy(
            title = finalTitle,
            siteUrl = feed.siteUrl.ifBlank { parsed.siteUrl },
            description = feed.description.ifBlank { parsed.description },
            lastFetchedAt = System.currentTimeMillis(),
            lastError = ""
        )
        dao.updateFeed(updated.toEntity())

        // 按 (feedId, guid) 去重：已存在的文章保留 id 与用户状态（已读/收藏/译文），只更新内容
        parsed.articles.forEach { a ->
            // 头图写独立 JSON，不写 Room（升 schema 会触发 DbBackup 删库）
            if (a.imageUrl.isNotBlank()) images.put(feed.id, a.guid, a.imageUrl)
            val existing = dao.articleByGuid(feed.id, a.guid)
            val entity = a.toEntity().let { fresh ->
                if (existing != null) {
                    fresh.copy(
                        id = existing.id,
                        read = existing.read,
                        starred = existing.starred,
                        translateMode = existing.translateMode,
                        translatedText = existing.translatedText,
                        translatedAt = existing.translatedAt,
                        fetchAt = existing.fetchAt
                    )
                } else fresh
            }
            dao.upsertArticle(entity)
        }
        images.flush()
        RefreshResult(feed.id, true, parsed.articles.size)
    }.getOrElse { e ->
        val msg = readable(e)
        dao.feed(feed.id)?.copy(lastFetchedAt = System.currentTimeMillis(), lastError = msg)
            ?.let { dao.updateFeed(it) }
        RefreshResult(feed.id, false, 0, msg)
    }

    /** 刷新全部启用的源 */
    suspend fun refreshAll(onProgress: (Int, Int) -> Unit = { _, _ -> }): List<RefreshResult> {
        val list = dao.feeds().filter { it.enabled }.map { it.toModel() }
        val out = mutableListOf<RefreshResult>()
        list.forEachIndexed { i, f ->
            out += refreshFeed(f)
            onProgress(i + 1, list.size)
        }
        return out
    }

    suspend fun markRead(id: Long) = dao.markRead(id)
    suspend fun setStarred(id: Long, starred: Boolean) = dao.setStarred(id, starred)
    suspend fun setMode(id: Long, mode: String) = dao.setMode(id, mode)
    suspend fun setTranslation(id: Long, text: String, mode: String) =
        dao.setTranslation(id, text, System.currentTimeMillis(), mode)

    /** 清空全部缓存（供设置页调用，返回清空条数由调用方再查 cacheCount） */
    suspend fun clearTranslateCache() = dao.cacheClear()
    suspend fun translateCacheCount(): Int = dao.cacheCount()

    private fun hostOf(url: String): String = try {
        java.net.URL(url).host
    } catch (e: Exception) { url }

    fun readable(e: Throwable): String {
        val m = e.message ?: ""
        return when {
            m.contains("Unable to resolve host") || m.contains("UnknownHost") -> "连不上服务器，检查网络或订阅地址"
            m.contains("timed out") || m.contains("timeout") || m.contains("failed to connect") -> "连接超时，稍后再试"
            m.startsWith("HTTP 4") -> "服务器拒绝访问（$m）"
            m.startsWith("HTTP 5") -> "服务器出错（$m）"
            m.isBlank() -> "刷新失败"
            else -> m
        }
    }
}
