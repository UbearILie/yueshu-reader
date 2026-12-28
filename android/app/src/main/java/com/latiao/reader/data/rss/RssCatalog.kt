package com.latiao.reader.data.rss

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * RSS 分类与内置订阅源。
 *
 * 设计要点（重要）：
 * - 订阅源的 Room 实体 **不加任何字段**。因为 DbBackup.resetIfVersionMismatch 会在
 *   Room 版本变化时备份并删除整个 rss_reader.db，加字段升版本会连带删掉用户已订阅的源、
 *   已读 / 收藏 / 译文。分类信息因此单独存在 SharedPreferences 里，以「feed URL → 分类名」
 *   的映射保存，URL 比自增 id 稳定（删了重加分类还在）。
 * - 内置分类与自定义分类一样可新建 / 重命名 / 删除；删过的分类记入墓碑，
 *   默认源 seed 不会把它们加回来。
 * - 默认订阅源按 sinceVersion 增量补齐，且用 URL 判重；seed 过一次后不会再补，
 *   用户删掉的默认源不会被强行加回来。老数据只补缺失字段，绝不覆盖用户改动。
 */
object RssCatalog {

    const val UNCATEGORIZED = "未分类"

    /** 内置七大分类，顺序即 UI 展示顺序 */
    val BUILTIN: List<String> = listOf("时尚", "科技", "文艺", "体育", "经济", "政治", "军事")

    /** 默认源清单版本：新增源时把新项的 since 设为 2、3…，老用户只会补新增项 */
    const val DEFAULTS_VERSION = 1

    data class DefaultFeed(
        val title: String,
        val url: String,
        val siteUrl: String,
        val category: String,
        val since: Int = 1
    )

    /** 实测可访问（2026-11）的优质订阅源，覆盖七大分类；中文源优先，境外源为辅 */
    val DEFAULT_FEEDS: List<DefaultFeed> = listOf(
        // 时尚
        DefaultFeed("Hypebeast 中文", "https://hypebeast.cn/feed", "https://hypebeast.cn/", "时尚"),
        DefaultFeed("NOWRE 潮流生活", "https://www.nowre.com/feed", "https://www.nowre.com/", "时尚"),
        DefaultFeed("Vogue", "https://www.vogue.com/feed/rss", "https://www.vogue.com/", "时尚"),
        DefaultFeed("Hypebeast", "https://hypebeast.com/feed", "https://hypebeast.com/", "时尚"),
        // 科技
        DefaultFeed("IT之家", "https://www.ithome.com/rss/", "https://www.ithome.com/", "科技"),
        DefaultFeed("少数派", "https://sspai.com/feed", "https://sspai.com/", "科技"),
        DefaultFeed("Solidot 奇客资讯", "https://www.solidot.org/index.rss", "https://www.solidot.org/", "科技"),
        DefaultFeed("爱范儿", "https://www.ifanr.com/feed", "https://www.ifanr.com/", "科技"),
        DefaultFeed("The Verge", "https://www.theverge.com/rss/index.xml", "https://www.theverge.com/", "科技"),
        // 文艺
        DefaultFeed("豆瓣书评", "https://www.douban.com/feed/review/book", "https://book.douban.com/", "文艺"),
        DefaultFeed("豆瓣影评", "https://www.douban.com/feed/review/movie", "https://movie.douban.com/", "文艺"),
        DefaultFeed("Literary Hub", "https://lithub.com/feed/", "https://lithub.com/", "文艺"),
        DefaultFeed("Aeon 随笔", "https://aeon.co/feed.rss", "https://aeon.co/", "文艺"),
        DefaultFeed("机核", "https://www.gcores.com/rss", "https://www.gcores.com/", "文艺"),
        // 体育
        DefaultFeed("中新网·体育", "https://www.chinanews.com.cn/rss/sports.xml", "https://www.chinanews.com.cn/", "体育"),
        DefaultFeed("ESPN", "https://www.espn.com/espn/rss/news", "https://www.espn.com/", "体育"),
        DefaultFeed("ESPN · NBA", "https://www.espn.com/espn/rss/nba/news", "https://www.espn.com/nba/", "体育"),
        DefaultFeed("Sky Sports", "https://www.skysports.com/rss/12040", "https://www.skysports.com/", "体育"),
        // 经济
        DefaultFeed("中新网·财经", "https://www.chinanews.com.cn/rss/finance.xml", "https://www.chinanews.com.cn/", "经济"),
        DefaultFeed("CNBC", "https://www.cnbc.com/id/20910258/device/rss/rss.html", "https://www.cnbc.com/", "经济"),
        DefaultFeed("NPR · 商业", "https://feeds.npr.org/1006/rss.xml", "https://www.npr.org/", "经济"),
        DefaultFeed("WSJ · 市场", "https://feeds.a.dj.com/rss/RSSMarketsMain.xml", "https://www.wsj.com/", "经济"),
        // 政治
        DefaultFeed("中新网·要闻", "https://www.chinanews.com.cn/rss/importnews.xml", "https://www.chinanews.com.cn/", "政治"),
        DefaultFeed("中新网·滚动", "https://www.chinanews.com.cn/rss/scroll-news.xml", "https://www.chinanews.com.cn/", "政治"),
        DefaultFeed("NPR News", "https://feeds.npr.org/1001/rss.xml", "https://www.npr.org/", "政治"),
        DefaultFeed("Politico Playbook", "https://rss.politico.com/playbook.xml", "https://www.politico.com/", "政治"),
        // 军事（重点类目）
        DefaultFeed("The War Zone", "https://www.twz.com/feed", "https://www.twz.com/", "军事"),
        DefaultFeed("Defense News", "https://www.defensenews.com/arc/outboundfeeds/rss/", "https://www.defensenews.com/", "军事"),
        DefaultFeed("Defense News·空战", "https://www.defensenews.com/arc/outboundfeeds/rss/category/air/?outputType=xml", "https://www.defensenews.com/", "军事"),
        DefaultFeed("Defense News·陆战", "https://www.defensenews.com/arc/outboundfeeds/rss/category/land/?outputType=xml", "https://www.defensenews.com/", "军事"),
        DefaultFeed("Military Times", "https://www.militarytimes.com/rss/", "https://www.militarytimes.com/", "军事"),
        DefaultFeed("Naval News", "https://www.navalnews.com/feed", "https://www.navalnews.com/", "军事"),
        DefaultFeed("Defense One", "https://www.defenseone.com/rss/all/", "https://www.defenseone.com/", "军事")
    )
}

/**
 * 分类的独立轻量存储。用 SharedPreferences + org.json，不引入 Room 依赖，也不碰数据库版本。
 * 所有写操作同步更新内存 StateFlow，让订阅源 Flow 能即时重组出带分类的 RssFeed。
 */
data class RssCategoryState(
    val custom: List<String> = emptyList(),
    /** key = feed url（trim 后），value = 分类名；缺项或空串表示未分类 */
    val assignment: Map<String, String> = emptyMap(),
    /** 已删除的预置分类（墓碑），防止默认源 seed 把分类加回来 */
    val removed: List<String> = emptyList(),
    /** 标为推荐的订阅源 URL 集合，推荐源的文章优先出现在头条 */
    val recommended: Set<String> = emptySet()
)

class RssCategoryStore(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("rss_catalog", Context.MODE_PRIVATE)
    private val _state: MutableStateFlow<RssCategoryState>

    val state: StateFlow<RssCategoryState>
        get() = _state.asStateFlow()

    init {
        _state = MutableStateFlow(load())
    }

    /** 预置 + 自定义，去掉已删除的，去重且保持顺序 */
    fun categories(): List<String> {
        val s = _state.value
        val gone = s.removed.toHashSet()
        return (RssCatalog.BUILTIN + s.custom.filter { it !in RssCatalog.BUILTIN })
            .filter { it !in gone }.distinct()
    }
    fun removedCategories(): List<String> = _state.value.removed.toList()

    fun isRecommended(url: String): Boolean = url.trim() in _state.value.recommended
    fun recommendedUrls(): Set<String> = _state.value.recommended.toSet()
    fun setRecommended(url: String, on: Boolean) {
        val u = url.trim()
        if (u.isEmpty()) return
        val s = _state.value
        val next = if (on) s.recommended + u else s.recommended - u
        if (next == s.recommended) return
        commit(s.copy(recommended = next))
    }

    fun custom(): List<String> = _state.value.custom.toList()

    fun categoryOf(url: String): String {
        val v = _state.value.assignment[url.trim()].orEmpty()
        return if (v.isBlank()) RssCatalog.UNCATEGORIZED else v
    }

    fun isBuiltin(name: String): Boolean = name in RssCatalog.BUILTIN

    /** 设置单个订阅源的分类；传空串或「未分类」表示移回未分类 */
    fun assign(url: String, category: String) {
        val u = url.trim()
        if (u.isEmpty()) return
        val s = _state.value
        val map = s.assignment.toMutableMap()
        val c = if (category == RssCatalog.UNCATEGORIZED) "" else category.trim()
        if (c.isEmpty()) map.remove(u) else map[u] = c
        commit(s.copy(assignment = map))
    }

    fun clearFor(url: String) {
        val u = url.trim()
        val s = _state.value
        if (!s.assignment.containsKey(u) && u !in s.recommended) return
        commit(s.copy(
            assignment = s.assignment.toMutableMap().apply { remove(u) },
            recommended = s.recommended - u
        ))
    }

    /**
     * 只在映射里尚无该 URL 时写入默认分类，不覆盖用户手动改过的归类，
     * 也不复活用户删掉的分类。返回是否发生了写入。
     */
    fun assignIfAbsent(url: String, category: String): Boolean {
        val u = url.trim()
        val s = _state.value
        if (s.assignment.containsKey(u)) return false
        if (u.isEmpty() || category.isBlank() || category in s.removed) return false
        commit(s.copy(assignment = s.assignment.toMutableMap().apply { put(u, category) }))
        return true
    }

    /** 新建分类；重名 / 空白 / 与「未分类」重名返回 false。允许重新启用曾删的预置名 */
    fun addCustom(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty() || n == RssCatalog.UNCATEGORIZED || n in categories()) return false
        val s = _state.value
        commit(s.copy(
            custom = s.custom + n,
            removed = s.removed.filter { it != n }
        ))
        return true
    }

    /** 重命名任意分类（含预置分类），同时把所有归属该分类的源一起改过去 */
    fun renameCategory(old: String, new: String): Boolean {
        val o = old.trim(); val n = new.trim()
        val s = _state.value
        if (o !in categories()) return false
        if (n.isEmpty() || n == RssCatalog.UNCATEGORIZED || n in categories()) return false
        val gone = s.removed.toMutableList()
        if (o in RssCatalog.BUILTIN && o !in gone) gone.add(o)
        val newCustom = if (n in RssCatalog.BUILTIN) s.custom.filter { it != o }
                        else s.custom.map { if (it == o) n else it }.let {
                            if (n !in it && o in RssCatalog.BUILTIN) it + n else it
                        }
        val newMap = s.assignment.mapValues { (_, v) -> if (v == o) n else v }
        commit(s.copy(
            custom = newCustom,
            assignment = newMap,
            removed = gone.filter { it != n }
        ))
        return true
    }

    /** 删除任意分类（含预置分类）；归属它的订阅源退回未分类，源本身不删 */
    fun removeCategory(name: String): Boolean {
        val n = name.trim()
        val s = _state.value
        if (n !in categories()) return false
        val newMap = s.assignment.toMutableMap()
        for ((k, v) in newMap.toMap()) if (v == n) newMap.remove(k)
        val gone = if (n in s.removed) s.removed else s.removed + n
        commit(s.copy(
            custom = s.custom.filter { it != n },
            assignment = newMap,
            removed = gone
        ))
        return true
    }

    // ---- 默认源增量补齐标记 ----
    fun seededVersion(): Int = sp.getInt(KEY_DEFAULTS_VERSION, 0)
    fun markSeeded(version: Int) = sp.edit().putInt(KEY_DEFAULTS_VERSION, version).apply()

    private fun commit(next: RssCategoryState) {
        _state.value = next
        sp.edit()
            .putString(KEY_CUSTOM, JSONArray().apply { next.custom.forEach { put(it) } }.toString())
            .putString(KEY_ASSIGN, JSONObject().apply {
                next.assignment.forEach { (k, v) -> put(k, v) }
            }.toString())
            .putString(KEY_REMOVED, JSONArray().apply { next.removed.forEach { put(it) } }.toString())
            .putString(KEY_RECOMMENDED, JSONArray().apply { next.recommended.forEach { put(it) } }.toString())
            .apply()
    }

    private fun load(): RssCategoryState {
        val custom = try {
            val arr = JSONArray(sp.getString(KEY_CUSTOM, "[]").orEmpty())
            List(arr.length()) { arr.getString(it) }.distinct().filter { it.isNotBlank() }
        } catch (_: Exception) { emptyList() }
        val assign = try {
            val obj = JSONObject(sp.getString(KEY_ASSIGN, "{}").orEmpty())
            val m = LinkedHashMap<String, String>()
            obj.keys().forEachRemaining { k -> m[k] = obj.optString(k, "") }
            m
        } catch (_: Exception) { emptyMap() }
        val removed = try {
            val arr = JSONArray(sp.getString(KEY_REMOVED, "[]").orEmpty())
            List(arr.length()) { arr.getString(it) }.distinct().filter { it.isNotBlank() }
        } catch (_: Exception) { emptyList() }
        val recommended = try {
            val arr = JSONArray(sp.getString(KEY_RECOMMENDED, "[]").orEmpty())
            List(arr.length()) { arr.getString(it) }.filter { it.isNotBlank() }.toHashSet()
        } catch (_: Exception) { emptySet() }
        return RssCategoryState(custom, assign, removed, recommended)
    }

    private companion object {
        const val KEY_CUSTOM = "custom"
        const val KEY_ASSIGN = "assignment"
        const val KEY_REMOVED = "removed"
        const val KEY_RECOMMENDED = "recommended"
        const val KEY_DEFAULTS_VERSION = "defaults_version"
    }
}
