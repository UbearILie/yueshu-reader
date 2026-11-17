package com.latiao.reader.ui.rss

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.latiao.reader.ReaderApplication
import com.latiao.reader.data.rss.RssArticle
import com.latiao.reader.data.rss.TranslateMode
import com.latiao.reader.util.ReaderPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** RSS 文章页 ViewModel：整篇翻译 + 三态切换 */
class RssArticleViewModel(
    application: Application,
    private val articleId: Long
) : AndroidViewModel(application) {

    private val app = application as ReaderApplication

    val article: StateFlow<RssArticle?> = app.rss.articleFlow(articleId).stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), null
    )
    val prefs: StateFlow<ReaderPrefs> = app.settings.prefs.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), ReaderPrefs()
    )

    private val _translating = MutableStateFlow(false)
    val translating: StateFlow<Boolean> = _translating.asStateFlow()

    private val _progress = MutableStateFlow("")
    val progress: StateFlow<String> = _progress.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    init {
        viewModelScope.launch { app.rss.markRead(articleId) }
    }

    fun currentMode(a: RssArticle): TranslateMode =
        runCatching { TranslateMode.valueOf(a.translateMode) }.getOrDefault(TranslateMode.ORIGINAL)

    fun setMode(mode: TranslateMode) {
        viewModelScope.launch { app.rss.setMode(articleId, mode.name) }
    }

    fun setStarred(starred: Boolean) {
        viewModelScope.launch { app.rss.setStarred(articleId, starred) }
    }

    /** 整篇一键翻译：逐段请求（命中缓存不消耗 token），完成后自动切到「对照」 */
    fun translate() {
        val a = article.value ?: return
        val cfg = prefs.value.toTranslateConfig()
        if (!cfg.enabled || !cfg.configured) {
            _error.value = "请先在设置里启用翻译并填写 API"
            return
        }
        if (_translating.value) return
        viewModelScope.launch {
            _translating.value = true
            _error.value = null
            runCatching {
                app.translator.translateArticle(a, cfg) { done, total ->
                    _progress.value = "翻译中 $done/$total"
                }
            }.onSuccess { text ->
                if (text.isBlank()) {
                    _error.value = "这篇文章没有可翻译的正文"
                } else {
                    app.rss.setTranslation(articleId, text, TranslateMode.DUAL.name)
                }
            }.onFailure { e ->
                _error.value = readable(e)
            }
            _translating.value = false
            _progress.value = ""
        }
    }

    fun consumeError() { _error.value = null }

    private fun readable(e: Throwable): String {
        val m = e.message ?: ""
        return when {
            m.contains("401") || m.contains("Incorrect API key") -> "API Key 无效，检查设置"
            m.contains("429") || m.contains("rate limit") -> "请求过于频繁，稍后再试"
            m.contains("Unable to resolve host") || m.contains("UnknownHost") -> "连不上翻译服务，检查网络或 API 地址"
            m.contains("timed out") || m.contains("timeout") -> "翻译请求超时，稍后再试"
            m.isBlank() -> "翻译失败"
            else -> m
        }
    }
}

class RssArticleViewModelFactory(
    private val app: ReaderApplication,
    private val articleId: Long
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
        RssArticleViewModel(app, articleId) as T
}
