package com.latiao.reader.ui.rss

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.latiao.reader.ReaderApplication
import com.latiao.reader.data.rss.RssArticle
import com.latiao.reader.data.rss.RssCatalog
import com.latiao.reader.data.rss.RssFeed
import com.latiao.reader.util.ReaderPrefs
import com.latiao.reader.util.RssAutoRefresh
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RssUiState(
    val refreshing: Boolean = false,
    val refreshProgress: String = "",
    val toast: String? = null
)

/** RSS 列表页 ViewModel */
class RssViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ReaderApplication
    private val catalog get() = app.rssCatalog

    val feeds: StateFlow<List<RssFeed>> = app.rss.feeds.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )
    val prefs: StateFlow<ReaderPrefs> = app.settings.prefs.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), ReaderPrefs()
    )

    /** 全部内置 + 用户自定义分类 */
    val categories: StateFlow<List<String>> = app.rss.categories.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), RssCatalog.BUILTIN
    )

    private val _selectedFeedId = MutableStateFlow(0L)
    val selectedFeedId: StateFlow<Long> = _selectedFeedId.asStateFlow()

    /** null = 不按分类筛选 */
    private val _selectedCategory = MutableStateFlow<String?>(null)
    val selectedCategory: StateFlow<String?> = _selectedCategory.asStateFlow()

    /** 只看推荐源的文章（头条推荐筛选） */
    private val _recommendedOnly = MutableStateFlow(false)
    val recommendedOnly: StateFlow<Boolean> = _recommendedOnly.asStateFlow()

    /** 文章列表：先按订阅源取，再按分类 / 推荐过滤；「全部」视图下推荐源优先排前 */
    val articles: StateFlow<List<RssArticle>> = combine(
        _selectedFeedId.flatMapLatest { app.rss.articles(it) },
        _selectedCategory,
        app.rss.feeds,
        _recommendedOnly
    ) { list, cat, feeds, recOnly ->
        val recIds = feeds.filter { it.recommended }.map { it.id }.toHashSet()
        var out = if (cat == null) list
        else {
            val ids = feeds.filter { it.category == cat }.map { it.id }.toHashSet()
            list.filter { it.feedId in ids }
        }
        if (recOnly) {
            out = out.filter { it.feedId in recIds }
        } else if (cat == null && _selectedFeedId.value == 0L && recIds.isNotEmpty()) {
            out = out.sortedWith(
                compareByDescending<RssArticle> { it.feedId in recIds }
                    .thenByDescending { it.publishedAt }
            )
        }
        out
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _ui = MutableStateFlow(RssUiState())
    val ui: StateFlow<RssUiState> = _ui.asStateFlow()

    /** 订阅源管理面板（添加 / 删除 / 启停 / 分类） */
    var showFeedManager by mutableStateOf(false)
        private set

    /** 设置面板（翻译 API 配置也在这里） */
    var showSettings by mutableStateOf(false)
        private set

    fun openFeedManager() { showFeedManager = true }
    fun closeFeedManager() { showFeedManager = false }
    fun openSettings() { showSettings = true }
    fun closeSettings() { showSettings = false }

    /** 选订阅源时清掉分类与推荐筛选 */
    fun selectFeed(id: Long) {
        _selectedFeedId.value = id
        if (id != 0L) {
            _selectedCategory.value = null
            _recommendedOnly.value = false
        }
    }

    /** 选分类时回到「全部订阅源」并清掉推荐筛选 */
    fun selectCategory(name: String?) {
        _selectedCategory.value = name
        if (name != null) {
            _selectedFeedId.value = 0L
            _recommendedOnly.value = false
        }
    }

    fun toggleRecommendedOnly() {
        val on = !_recommendedOnly.value
        _recommendedOnly.value = on
        if (on) {
            _selectedCategory.value = null
            _selectedFeedId.value = 0L
        }
    }

    // ------------------------------------------------------------ 分类管理
    fun addCategory(name: String) {
        val ok = catalog.addCustom(name)
        toast(if (ok) "已新建分类「${name.trim()}」" else "分类名不能为空、不能与已有分类重复")
    }

    fun renameCategory(old: String, new: String) {
        val ok = catalog.renameCategory(old, new)
        toast(if (ok) "分类已改名为「${new.trim()}」" else "改名失败：名字为空或与其他分类重复")
        if (ok && _selectedCategory.value == old) _selectedCategory.value = new.trim()
    }

    fun removeCategory(name: String) {
        val ok = catalog.removeCategory(name)
        toast(if (ok) "已删除分类「$name」，源已移回未分类" else "删除失败：分类不存在")
        if (ok && _selectedCategory.value == name) _selectedCategory.value = null
    }

    fun isBuiltinCategory(name: String): Boolean = catalog.isBuiltin(name)

    fun setFeedCategory(id: Long, category: String) {
        viewModelScope.launch {
            app.rss.setFeedCategory(id, category)
            toast("已归入「$category」")
        }
    }

    fun refresh() {
        if (isRefreshing()) return
        viewModelScope.launch {
            _ui.value = _ui.value.copy(refreshing = true, refreshProgress = "准备刷新…")
            val results = app.rss.refreshAll { done, total ->
                _ui.value = _ui.value.copy(refreshProgress = "刷新 $done/$total")
            }
            val ok = results.count { it.ok }
            val totalNew = results.sumOf { it.count }
            _ui.value = _ui.value.copy(
                refreshing = false,
                refreshProgress = "",
                toast = if (results.isEmpty()) "还没有订阅源" else "刷新完成：$ok/${results.size} 个源，共 $totalNew 篇"
            )
        }
    }

    // ------------------------------------------------------------ 自动刷新
    /** 手动与自动共用的 in-flight 锁，避免两路刷新互相叠加 */
    private var refreshJob: Job? = null
    private fun isRefreshing(): Boolean = refreshJob?.isActive == true || _ui.value.refreshing

    /**
     * 进入 RSS 页 / 从后台回到前台时调用。静默刷新：不弹进度、不弹 toast，
     * 只更新列表；按设置里的模式与时间点判定，每轮至多触发一次。
     */
    fun maybeAutoRefresh() {
        if (isRefreshing()) return
        refreshJob = viewModelScope.launch {
            val p = try { app.settings.prefs.first() } catch (e: Exception) { ReaderPrefs() }
            val now = System.currentTimeMillis()
            val d = RssAutoRefresh.decide(
                p.rssRefreshMode, p.rssRefreshHours, p.rssRefreshTimes, p.rssAutoLastAt, now
            )
            if (!d.due) return@launch
            // 自动刷新不显示全屏进度，仅在状态里安静标记，避免打断阅读
            _ui.value = _ui.value.copy(refreshing = true, refreshProgress = "")
            try {
                val results = app.rss.refreshAll()
                // 只有确实抓到了源才算成功刷新，避免离线空转把时间点推进去
                if (results.isNotEmpty()) app.settings.setRssAutoLastAt(d.markAt)
            } finally {
                _ui.value = _ui.value.copy(refreshing = false, refreshProgress = "")
            }
        }
    }

    fun addFeed(title: String, url: String, category: String, onDone: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            runCatching { app.rss.addFeed(title, url, category) }
                .onSuccess { id ->
                    _selectedFeedId.value = id
                    _selectedCategory.value = null
                    closeFeedManager()
                    onDone(true, "已添加，正在获取文章…")
                    val feed = app.rss.feed(id)
                    if (feed != null) {
                        val r = app.rss.refreshFeed(feed)
                        _ui.value = _ui.value.copy(
                            toast = if (r.ok) "已添加，获取 ${r.count} 篇" else "已添加，但抓取失败：${r.error}"
                        )
                    }
                }
                .onFailure { onDone(false, it.message ?: "添加失败") }
        }
    }

    fun deleteFeed(id: Long) {
        viewModelScope.launch {
            app.rss.deleteFeed(id)
            if (_selectedFeedId.value == id) _selectedFeedId.value = 0L
            _ui.value = _ui.value.copy(toast = "已删除订阅源及其文章")
        }
    }

    fun setFeedEnabled(id: Long, enabled: Boolean) {
        viewModelScope.launch { app.rss.setFeedEnabled(id, enabled) }
    }

    fun setFeedRecommended(id: Long, on: Boolean) {
        viewModelScope.launch {
            app.rss.setFeedRecommended(id, on)
            toast(if (on) "已设为推荐源，文章将优先出现在头条" else "已取消推荐")
        }
    }

    fun markRead(id: Long) {
        viewModelScope.launch { app.rss.markRead(id) }
    }

    fun consumeToast() { _ui.value = _ui.value.copy(toast = null) }

    private fun toast(msg: String) { _ui.value = _ui.value.copy(toast = msg) }
}
