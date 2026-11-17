package com.latiao.reader.ui.discover

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.latiao.reader.data.opds.OpdsEntry
import com.latiao.reader.data.opds.OpdsFeed
import com.latiao.reader.data.opds.OpdsRepository
import com.latiao.reader.data.opds.OpdsSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class DiscoverUiState(
    val loading: Boolean = false,
    val error: String? = null,
    val feed: OpdsFeed? = null,
    val query: String = "",
    val nextUrl: String? = null,
    val appending: Boolean = false,
    /** 正在展开详情的条目 */
    val detail: OpdsEntry? = null,
    val detailLoading: Boolean = false
)

class DiscoverViewModel(private val repo: OpdsRepository) : ViewModel() {

    private val _state = MutableStateFlow(DiscoverUiState())
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private val _sources = MutableStateFlow<List<OpdsSource>>(emptyList())
    val sources: StateFlow<List<OpdsSource>> = _sources.asStateFlow()

    private val _currentSource = MutableStateFlow<OpdsSource?>(null)
    val currentSource: StateFlow<OpdsSource?> = _currentSource.asStateFlow()

    var showSourceManager by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            repo.sources.collect { list ->
                _sources.value = list
                if (_currentSource.value == null) {
                    _currentSource.value = list.firstOrNull()
                    if (list.isNotEmpty()) browse()
                }
            }
        }
    }

    fun openSourceManager() { showSourceManager = true }
    fun closeSourceManager() { showSourceManager = false }

    fun selectSource(source: OpdsSource) {
        _currentSource.value = source
        _state.value = _state.value.copy(feed = null, error = null, nextUrl = null)
        browse()
    }

    fun onQueryChange(v: String) {
        _state.value = _state.value.copy(query = v)
    }

    fun browse() {
        val source = _currentSource.value ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            runCatching { repo.browse(source) }
                .onSuccess { feed ->
                    _state.value = _state.value.copy(
                        loading = false,
                        feed = feed,
                        nextUrl = feed.nextUrl,
                        error = if (feed.entries.isEmpty()) "没有找到内容" else null
                    )
                }
                .onFailure { e ->
                    _state.value = _state.value.copy(loading = false, error = readable(e))
                }
        }
    }

    fun search(query: String = _state.value.query) {
        val source = _currentSource.value ?: return
        val q = query.trim()
        if (q.isEmpty()) { browse(); return }
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null, query = q)
            runCatching { repo.search(source, q) }
                .onSuccess { feed ->
                    _state.value = _state.value.copy(
                        loading = false,
                        feed = feed,
                        nextUrl = feed.nextUrl,
                        error = if (feed.entries.isEmpty()) "没有找到「$q」的结果" else null
                    )
                }
                .onFailure { e ->
                    _state.value = _state.value.copy(loading = false, error = readable(e))
                }
        }
    }

    fun loadMore() {
        val source = _currentSource.value ?: return
        val next = _state.value.nextUrl ?: return
        if (_state.value.appending) return
        viewModelScope.launch {
            _state.value = _state.value.copy(appending = true)
            runCatching { repo.browse(source, next) }
                .onSuccess { feed ->
                    val merged = _state.value.feed
                    _state.value = _state.value.copy(
                        appending = false,
                        feed = merged?.copy(
                            entries = merged.entries + feed.entries,
                            nextUrl = feed.nextUrl
                        ) ?: feed,
                        nextUrl = feed.nextUrl
                    )
                }
                .onFailure { _state.value = _state.value.copy(appending = false) }
        }
    }

    /** 点开一本书：拿详情（下载直链 / 简介） */
    fun openDetail(entry: OpdsEntry) {
        val source = _currentSource.value ?: return
        if (entry.downloads.isNotEmpty()) {
            _state.value = _state.value.copy(detail = entry, detailLoading = false)
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(detail = entry, detailLoading = true)
            val detail = runCatching { repo.detail(source, entry) }.getOrDefault(entry)
            _state.value = _state.value.copy(detail = detail, detailLoading = false)
        }
    }

    /** 进入分类 / 子目录 feed（导航型条目，如 Gutenberg 的 Subjects） */
    fun browseInto(entry: OpdsEntry) {
        val source = _currentSource.value ?: return
        val href = entry.detailUrl ?: return
        val url = repo.resolve(source, href)
        closeDetail()
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            runCatching { repo.feedAt(source, url) }
                .onSuccess { feed ->
                    _state.value = _state.value.copy(
                        loading = false,
                        feed = feed,
                        nextUrl = feed.nextUrl,
                        error = if (feed.entries.isEmpty()) "这个分类是空的" else null
                    )
                }
                .onFailure { e ->
                    _state.value = _state.value.copy(loading = false, error = readable(e))
                }
        }
    }

    fun closeDetail() {
        _state.value = _state.value.copy(detail = null, detailLoading = false)
    }

    fun download(entry: OpdsEntry, href: String? = null) {
        val source = _currentSource.value ?: return
        val link = href?.let { h -> entry.downloads.firstOrNull { it.href == h } }
            ?: entry.downloads.firstOrNull { it.bookType == com.latiao.reader.model.BookType.EPUB }
            ?: entry.downloads.firstOrNull()
        if (link != null) repo.startDownload(source, entry, link)
        else repo.downloadBest(source, entry)
    }

    fun addSource(name: String, url: String, user: String, pass: String, onDone: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            val u = url.trim()
            if (!u.startsWith("http://") && !u.startsWith("https://")) {
                onDone(false, "地址要以 http:// 或 https:// 开头")
                return@launch
            }
            runCatching { repo.addSource(name.trim(), u, user, pass) }
                .onSuccess {
                    // 源列表刷新后自动切到刚添加的那个
                    val list = repo.sources.first()
                    list.lastOrNull()?.let { selectSource(it) }
                    onDone(true, "已添加")
                }
                .onFailure { onDone(false, it.message ?: "添加失败") }
        }
    }

    fun deleteSource(id: String) {
        viewModelScope.launch { repo.deleteSource(id) }
    }

    fun clearDownloads() = repo.clearFinished()

    private fun readable(e: Throwable): String {
        val m = e.message ?: ""
        return when {
            m.contains("Unable to resolve host") || m.contains("UnknownHost") -> "连不上书库，检查网络或书库地址"
            m.contains("timed out") || m.contains("timeout") -> "连接超时，稍后再试"
            m.startsWith("HTTP 4") -> "书库拒绝访问（$m）"
            m.startsWith("HTTP 5") -> "书库服务器出错（$m）"
            m.isBlank() -> "加载失败"
            else -> m
        }
    }
}

class DiscoverViewModelFactory(
    private val repo: OpdsRepository
) : androidx.lifecycle.ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
        DiscoverViewModel(repo) as T
}
