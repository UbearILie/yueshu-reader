package com.latiao.reader.data.collections

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.latiao.reader.data.rss.RssCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Windows Phone 8 标准 20 色强调色板（与桌面端一致） */
object Wp8Palette {
    data class Entry(val name: String, val hex: String)
    val COLORS: List<Entry> = listOf(
        Entry("青柠", "#A4C400"), Entry("草绿", "#60A917"), Entry("翡翠", "#008A00"), Entry("青", "#1BA1E2"),
        Entry("钴蓝", "#0050EF"), Entry("靛", "#6A00FF"), Entry("紫罗兰", "#AA00FF"), Entry("粉", "#F472D0"),
        Entry("洋红", "#D80073"), Entry("深红", "#A20025"), Entry("红", "#E51400"), Entry("橙", "#FA6800"),
        Entry("琥珀", "#F0A30A"), Entry("黄", "#E3C800"), Entry("棕", "#825A2C"), Entry("橄榄", "#6D8764"),
        Entry("钢蓝灰", "#647687"), Entry("藕紫", "#76608A"), Entry("赭", "#A0522D"), Entry("灰褐", "#87794E")
    )
    const val DEFAULT = "#0050EF"
    fun colorFor(index: Int): String = COLORS[((index % COLORS.size) + COLORS.size) % COLORS.size].hex
    fun isHex(s: String?): Boolean = s != null && Regex("^#[0-9a-fA-F]{6}$").matches(s)
}

/** 合集：RSS 分类与书单共用同一套结构（封面 / 一句简介 / 色块 / 手动排序 / 多归属） */
data class CollectionItem(
    val id: String,
    val kind: String,          // KIND_RSS | KIND_BOOKS
    val name: String,
    val note: String = "",
    val cover: String = "",    // 本地图片绝对路径；空则显示色块
    val color: String = Wp8Palette.DEFAULT,
    val order: Int = 0,
    val builtin: Boolean = false
)

data class CollectionsState(
    val collections: List<CollectionItem> = emptyList(),
    /** feed url -> 合集 id 列表（多归属） */
    val rssLinks: Map<String, List<String>> = emptyMap(),
    /** book id (字符串) -> 合集 id 列表（多归属） */
    val bookLinks: Map<String, List<String>> = emptyMap(),
    /** 推荐源 URL 集合，推荐源文章优先出现在头条 */
    val recommended: Set<String> = emptySet()
)

/**
 * 合集独立轻量存储（SharedPreferences + org.json），不碰 Room，不升数据库版本。
 * 首次启动时把旧版 rss_catalog 的分类 / 归类 / 墓碑 / 推荐迁移过来，之后以合集模型为准。
 * 读取旧版 SharedPreferences 仅用于迁移，不修改旧数据（降级仍可用）。
 */
class CollectionsStore(context: Context) {

    companion object {
        const val KIND_RSS = "rss"
        const val KIND_BOOKS = "books"
        private const val PREF = "collections_v3"
        private const val LEGACY_PREF = "rss_catalog"
    }

    private val app = context.applicationContext
    private val sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private val _state: MutableStateFlow<CollectionsState>

    val state: StateFlow<CollectionsState>
        get() = _state.asStateFlow()

    init {
        // 注意顺序：_state 必须先初始化，再走 migrateLegacy()。
        // migrateLegacy 末尾会 commit() 写 _state.value，若在初始化表达式里调用会读到未赋值的 _state 直接 NPE（启动闪退）。
        val seeded = sp.getInt(KEY_SEED, 0) >= 1
        _state = MutableStateFlow(if (seeded) readState() else CollectionsState())
        if (!seeded) migrateLegacy()
    }

    // ------------------------------------------------------------ 查询
    fun collections(kind: String? = null): List<CollectionItem> =
        _state.value.collections.filter { kind == null || it.kind == kind }.sortedBy { it.order }

    fun collection(id: String): CollectionItem? = _state.value.collections.firstOrNull { it.id == id }

    fun collectionByName(kind: String, name: String): CollectionItem? {
        val n = name.trim()
        if (n.isEmpty()) return null
        return _state.value.collections.firstOrNull { it.kind == kind && it.name == n }
    }

    fun linkIds(kind: String, key: String): List<String> {
        val k = key.trim()
        if (k.isEmpty()) return emptyList()
        val map = if (kind == KIND_RSS) _state.value.rssLinks else _state.value.bookLinks
        return (map[k] ?: emptyList()).filter { id -> collection(id)?.kind == kind }
    }

    fun rssLinksOf(url: String): List<String> = linkIds(KIND_RSS, url)
    fun bookLinksOf(bookId: Long): List<String> = linkIds(KIND_BOOKS, bookId.toString())

    /** 订阅源所属分类名列表（按合集顺序） */
    fun rssCategoryNames(url: String): List<String> {
        val ids = rssLinksOf(url).toSet()
        return collections(KIND_RSS).filter { it.id in ids }.map { it.name }
    }

    fun categoryName(url: String): String = rssCategoryNames(url).firstOrNull() ?: RssCatalog.UNCATEGORIZED

    fun categoryColor(url: String): String =
        collections(KIND_RSS).firstOrNull { it.id in rssLinksOf(url) }?.color ?: Wp8Palette.DEFAULT

    fun isRecommended(url: String): Boolean = url.trim() in _state.value.recommended
    fun recommendedUrls(): Set<String> = _state.value.recommended.toSet()

    // ------------------------------------------------------------ 推荐
    fun setRecommended(url: String, on: Boolean) {
        val u = url.trim()
        if (u.isEmpty()) return
        val s = _state.value
        val next = if (on) s.recommended + u else s.recommended - u
        if (next == s.recommended) return
        commit(s.copy(recommended = next))
    }

    // ------------------------------------------------------------ 合集增删改
    /** 新建合集；空白、重名（同 kind）、保留名「未分类」返回 null */
    fun add(kind: String, name: String, note: String = "", cover: String = "", color: String? = null): CollectionItem? {
        val n = name.trim()
        if (n.isEmpty() || n == RssCatalog.UNCATEGORIZED) return null
        if (collectionByName(kind, n) != null) return null
        val list = collections(kind)
        val order = (list.maxOfOrNull { it.order } ?: -1) + 1
        val item = CollectionItem(
            id = newId(),
            kind = kind,
            name = n,
            note = note.trim(),
            cover = cover.trim(),
            color = if (Wp8Palette.isHex(color)) color!! else Wp8Palette.colorFor(order),
            order = order,
            builtin = false
        )
        commit(_state.value.copy(collections = _state.value.collections + item))
        return item
    }

    fun update(
        id: String,
        name: String? = null,
        note: String? = null,
        cover: String? = null,
        color: String? = null
    ): Boolean {
        val cur = collection(id) ?: return false
        var nextName = cur.name
        if (name != null) {
            val n = name.trim()
            if (n.isEmpty() || n == RssCatalog.UNCATEGORIZED) return false
            if (_state.value.collections.any { it.kind == cur.kind && it.id != id && it.name == n }) return false
            nextName = n
        }
        val next = cur.copy(
            name = nextName,
            note = if (note != null) note.trim() else cur.note,
            cover = if (cover != null) cover.trim() else cur.cover,
            color = if (Wp8Palette.isHex(color)) color!! else cur.color
        )
        commit(_state.value.copy(collections = _state.value.collections.map { if (it.id == id) next else it }))
        return true
    }

    /** 删除合集；只清链接，不删对象（订阅源 / 书都不动） */
    fun remove(id: String): Boolean {
        val cur = collection(id) ?: return false
        val s = _state.value
        val rss = s.rssLinks.mapValues { (_, v) -> v.filter { it != id } }.filterValues { it.isNotEmpty() }
        val books = s.bookLinks.mapValues { (_, v) -> v.filter { it != id } }.filterValues { it.isNotEmpty() }
        commit(s.copy(
            collections = s.collections.filter { it.id != id },
            rssLinks = rss,
            bookLinks = books
        ))
        return true
    }

    fun move(id: String, dir: Int): Boolean {
        val cur = collection(id) ?: return false
        val list = collections(cur.kind).toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val j = i + dir
        if (i < 0 || j < 0 || j >= list.size) return false
        val moved = list.removeAt(i)
        list.add(j, moved)
        return reorder(cur.kind, list.map { it.id })
    }

    fun reorder(kind: String, ids: List<String>): Boolean {
        val list = collections(kind)
        val byId = list.associateBy { it.id }
        val ordered = ids.mapNotNull { byId[it] }.toMutableList()
        // 未在 ids 里的合集按原顺序补在后面，避免丢失
        ordered.addAll(list.filter { c -> ordered.none { it.id == c.id } })
        val orderMap = ordered.mapIndexed { idx, c -> c.id to idx }.toMap()
        val all = _state.value.collections.map { c ->
            if (c.kind == kind && orderMap.containsKey(c.id)) c.copy(order = orderMap[c.id]!!) else c
        }
        commit(_state.value.copy(collections = all))
        return true
    }

    // ------------------------------------------------------------ 多对多链接
    fun setLinks(kind: String, key: String, ids: List<String>) {
        val k = key.trim()
        if (k.isEmpty()) return
        val clean = ids.distinct().filter { collection(it)?.kind == kind }
        val s = _state.value
        val cur = if (kind == KIND_RSS) s.rssLinks else s.bookLinks
        val next = cur.toMutableMap()
        if (clean.isEmpty()) next.remove(k) else next[k] = clean
        commit(if (kind == KIND_RSS) s.copy(rssLinks = next) else s.copy(bookLinks = next))
    }

    fun toggleLink(kind: String, key: String, collectionId: String) {
        val cur = linkIds(kind, key).toMutableList()
        if (cur.contains(collectionId)) cur.remove(collectionId) else cur.add(collectionId)
        setLinks(kind, key, cur)
    }

    /** 若该对象尚无任何归属，则写入一个默认合集（不覆盖用户手动改过的归类） */
    fun linkIfAbsent(kind: String, key: String, collectionId: String): Boolean {
        if (key.isBlank()) return false
        if (collection(collectionId)?.kind != kind) return false
        if (linkIds(kind, key).isNotEmpty()) return false
        setLinks(kind, key, listOf(collectionId))
        return true
    }

    fun clearForRss(url: String) {
        val u = url.trim()
        val s = _state.value
        val nextLinks = s.rssLinks.toMutableMap().apply { remove(u) }
        val nextRec = if (u in s.recommended) s.recommended - u else s.recommended
        if (nextLinks == s.rssLinks && nextRec == s.recommended) return
        commit(s.copy(rssLinks = nextLinks, recommended = nextRec))
    }

    fun forgetBook(bookId: Long) {
        val k = bookId.toString()
        val s = _state.value
        if (!s.bookLinks.containsKey(k)) return
        commit(s.copy(bookLinks = s.bookLinks.toMutableMap().apply { remove(k) }))
    }

    // ------------------------------------------------------------ 默认源 seed 版本
    fun seededVersion(): Int = sp.getInt(KEY_DEFAULTS_VERSION, 0)
    fun markSeeded(version: Int) = sp.edit().putInt(KEY_DEFAULTS_VERSION, version).apply()

    // ------------------------------------------------------------ 持久化 / 迁移
    private fun commit(next: CollectionsState) {
        _state.value = next
        val cols = JSONArray()
        next.collections.forEach { c ->
            cols.put(JSONObject().apply {
                put("id", c.id); put("kind", c.kind); put("name", c.name)
                put("note", c.note); put("cover", c.cover); put("color", c.color)
                put("order", c.order); put("builtin", c.builtin)
            })
        }
        val rss = JSONObject()
        next.rssLinks.forEach { (k, v) -> rss.put(k, JSONArray().apply { v.forEach { put(it) } }) }
        val books = JSONObject()
        next.bookLinks.forEach { (k, v) -> books.put(k, JSONArray().apply { v.forEach { put(it) } }) }
        val rec = JSONArray().apply { next.recommended.forEach { put(it) } }
        sp.edit()
            .putInt(KEY_SEED, 1)
            .putString(KEY_COLLECTIONS, cols.toString())
            .putString(KEY_RSS_LINKS, rss.toString())
            .putString(KEY_BOOK_LINKS, books.toString())
            .putString(KEY_RECOMMENDED, rec.toString())
            .apply()
    }

    private fun readState(): CollectionsState {
        val cols = mutableListOf<CollectionItem>()
        runCatching {
            val arr = JSONArray(sp.getString(KEY_COLLECTIONS, "[]").orEmpty())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val kind = o.optString("kind", KIND_RSS)
                cols.add(
                    CollectionItem(
                        id = o.optString("id").ifBlank { newId() },
                        kind = if (kind == KIND_BOOKS) KIND_BOOKS else KIND_RSS,
                        name = o.optString("name"), note = o.optString("note"),
                        cover = o.optString("cover"),
                        color = if (Wp8Palette.isHex(o.optString("color"))) o.optString("color") else Wp8Palette.DEFAULT,
                        order = o.optInt("order", i), builtin = o.optBoolean("builtin", false)
                    )
                )
            }
        }
        return CollectionsState(
            collections = cols,
            rssLinks = readLinks(sp.getString(KEY_RSS_LINKS, "{}").orEmpty()),
            bookLinks = readLinks(sp.getString(KEY_BOOK_LINKS, "{}").orEmpty()),
            recommended = readStringSet(sp.getString(KEY_RECOMMENDED, "[]").orEmpty()).toSet()
        )
    }

    private fun migrateLegacy(): CollectionsState {
        val legacy = app.getSharedPreferences(LEGACY_PREF, Context.MODE_PRIVATE)
        val removed = readStringSet(legacy.getString("removed", "[]").orEmpty()).toSet()
        val custom = readStringSet(legacy.getString("custom", "[]").orEmpty())
        val assignment = runCatching {
            val o = JSONObject(legacy.getString("assignment", "{}").orEmpty())
            val m = LinkedHashMap<String, String>()
            o.keys().forEachRemaining { k -> m[k.trim()] = o.optString(k, "").trim() }
            m
        }.getOrDefault(emptyMap())
        val recommended = readStringSet(legacy.getString("recommended", "[]").orEmpty()).toSet()
        val oldDefaultsVersion = legacy.getInt("defaults_version", 0)

        val list = mutableListOf<CollectionItem>()
        fun addCol(name: String, builtin: Boolean) {
            val n = name.trim()
            if (n.isEmpty() || n == RssCatalog.UNCATEGORIZED || n in removed) return
            if (list.any { it.name == n }) return
            list.add(
                CollectionItem(
                    id = newId(), kind = KIND_RSS, name = n,
                    color = Wp8Palette.colorFor(list.size), order = list.size, builtin = builtin
                )
            )
        }
        RssCatalog.BUILTIN.forEach { addCol(it, true) }
        custom.forEach { addCol(it, false) }
        assignment.values.forEach { if (it.isNotBlank() && it != RssCatalog.UNCATEGORIZED) addCol(it, false) }

        val byName = list.associateBy { it.name }
        val links = LinkedHashMap<String, List<String>>()
        assignment.forEach { (url, cat) ->
            if (url.isNotBlank() && cat.isNotBlank() && cat != RssCatalog.UNCATEGORIZED) {
                byName[cat]?.let { links[url] = listOf(it.id) }
            }
        }
        val migrated = CollectionsState(collections = list, rssLinks = links, recommended = recommended)
        commit(migrated)
        sp.edit().putInt(KEY_DEFAULTS_VERSION, oldDefaultsVersion).apply()
        return migrated
    }

    private fun readLinks(raw: String): Map<String, List<String>> = runCatching {
        val o = JSONObject(raw)
        val m = LinkedHashMap<String, List<String>>()
        o.keys().forEachRemaining { k ->
            val arr = o.optJSONArray(k) ?: return@forEachRemaining
            val list = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            if (list.isNotEmpty()) m[k] = list
        }
        m
    }.getOrDefault(emptyMap())

    private fun readStringSet(raw: String): List<String> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.distinct()
    }.getOrDefault(emptyList())

    private fun newId(): String = "c" + System.currentTimeMillis().toString(36) + UUID.randomUUID().toString().take(4)
}

/** 把用户挑的图片压到最长边 480px 存进应用私有目录，返回绝对路径；失败返回 null */
fun saveCollectionCover(context: Context, uri: Uri): String? = runCatching {
    val src = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
    val max = 480
    val scale = minOf(1f, max.toFloat() / maxOf(src.width, src.height).coerceAtLeast(1))
    val w = maxOf(1, (src.width * scale).toInt())
    val h = maxOf(1, (src.height * scale).toInt())
    val scaled = if (w == src.width && h == src.height) src else Bitmap.createScaledBitmap(src, w, h, true)
    val dir = File(context.filesDir, "collections").apply { mkdirs() }
    val file = File(dir, "col_${UUID.randomUUID().toString().take(8)}.jpg")
    FileOutputStream(file).use { out -> scaled.compress(Bitmap.CompressFormat.JPEG, 84, out) }
    file.absolutePath
}.getOrNull()

fun deleteCollectionCover(path: String?) {
    if (path.isNullOrBlank()) return
    if (!path.contains(File.separator + "collections" + File.separator)) return
    runCatching { File(path).delete() }
}

private const val KEY_SEED = "seed_version"
private const val KEY_COLLECTIONS = "collections"
private const val KEY_RSS_LINKS = "rss_links"
private const val KEY_BOOK_LINKS = "book_links"
private const val KEY_RECOMMENDED = "recommended"
private const val KEY_DEFAULTS_VERSION = "defaults_version"
