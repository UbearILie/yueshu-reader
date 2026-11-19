package com.latiao.reader.ui.rss
import com.latiao.reader.ui.theme.PressIconButton
import com.latiao.reader.ui.theme.PressFilterChip

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import android.webkit.WebView
import com.latiao.reader.data.rss.RssParser
import com.latiao.reader.data.rss.TranslateMode
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RssArticleScreen(
    vm: RssArticleViewModel,
    onBack: () -> Unit
) {
    val article by vm.article.collectAsState()
    val translating by vm.translating.collectAsState()
    val progress by vm.progress.collectAsState()
    val error by vm.error.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val app = context.applicationContext as com.latiao.reader.ReaderApplication
    val prefs by app.settings.prefs.collectAsState(initial = com.latiao.reader.util.ReaderPrefs())
    val scope = rememberCoroutineScope()
    var showTts by remember { mutableStateOf(false) }
    val ttsState by app.tts.state.collectAsState()
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    LaunchedEffect(prefs.ttsVoiceId, prefs.ttsMood, prefs.ttsCacheLimit) {
        app.tts.configure(
            com.latiao.reader.data.tts.TtsVoices.byId(prefs.ttsVoiceId).short,
            prefs.ttsMood, prefs.ttsCacheLimit
        )
    }
    /** 按下朗读按钮：从当前页面展示的第一句话开始，正文自动跟着朗读走 */
    fun openReadAloud() {
        val a = article
        val fallback = if (a != null) {
            when (vm.currentMode(a)) {
                TranslateMode.TRANSLATED -> a.translatedText
                TranslateMode.DUAL -> a.contentText + "\n" + a.translatedText
                else -> a.contentText
            }
        } else ""
        app.tts.configure(
            com.latiao.reader.data.tts.TtsVoices.byId(prefs.ttsVoiceId).short,
            prefs.ttsMood, prefs.ttsCacheLimit
        )
        fun speakText(text: String) {
            if (text.isBlank()) {
                scope.launch { snackbar.showSnackbar("这篇文章没有可朗读的正文") }
                return
            }
            val key = "rss:${a?.id ?: ""}|from:${text.length}|${text.take(80)}"
            app.tts.speak(text, key)
            showTts = true
        }
        val wv = webViewRef
        if (wv == null || fallback.isBlank()) { speakText(fallback); return }
        // WebView 里所见即所读：取视口顶部那一行到文末的纯文本
        wv.evaluateJavascript(visibleTailJs()) { result ->
            val tail = runCatching {
                val inner = org.json.JSONTokener(result).nextValue() as? String
                inner?.let { org.json.JSONObject(it).optString("text") }.orEmpty()
            }.getOrNull().orEmpty()
            speakText(if (tail.isNotBlank()) tail else fallback)
        }
    }

    LaunchedEffect(error) {
        error?.let { snackbar.showSnackbar(it); vm.consumeError() }
    }

    val mode = article?.let { vm.currentMode(it) } ?: TranslateMode.ORIGINAL
    val hasTranslation = article?.translatedText?.isNotBlank() == true

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        article?.title ?: "文章",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    PressIconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    article?.let { a ->
                        PressIconButton(onClick = { vm.setStarred(!a.starred) }) {
                            Icon(
                                Icons.Default.Star,
                                contentDescription = "收藏",
                                tint = if (a.starred) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    PressIconButton(onClick = vm::translate, enabled = !translating) {
                        if (translating) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Translate, contentDescription = "整篇翻译")
                        }
                    }
                    PressIconButton(onClick = { openReadAloud() }) {
                        Icon(Icons.Default.VolumeUp, contentDescription = "朗读文章")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {

            if (translating) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    if (progress.isBlank()) "正在翻译…" else progress,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                )
            }

            // 原文 / 译文 / 对照
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TranslateMode.entries.forEach { m ->
                    PressFilterChip(
                        selected = mode == m,
                        onClick = { vm.setMode(m) },
                        label = {
                            Text(
                                when (m) {
                                    TranslateMode.ORIGINAL -> "原文"
                                    TranslateMode.TRANSLATED -> "译文"
                                    TranslateMode.DUAL -> "对照"
                                }
                            )
                        }
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    if (hasTranslation) "已缓存译文" else "尚未翻译",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasTranslation) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }

            val a = article
            if (a == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Column
            }

            if (mode != TranslateMode.ORIGINAL && !hasTranslation) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("这篇文章还没有译文", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "点右上角的翻译按钮，整篇一键翻译（重复的段落会命中缓存，不重复消耗 token）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                return@Column
            }

            val html = when (mode) {
                TranslateMode.ORIGINAL -> a.contentHtml.ifBlank { a.summary }
                TranslateMode.TRANSLATED -> textToHtml(a.translatedText)
                TranslateMode.DUAL -> RssParser.buildDualHtml(a, a.translatedText)
            }
            ArticleWebView(
                html = wrapArticleHtml(html),
                ttsSentence = ttsState.currentText,
                onWebView = { webViewRef = it }
            )

            if (showTts) {
                com.latiao.reader.ui.common.TtsBar(
                    player = app.tts,
                    onDismiss = { showTts = false },
                    voiceId = prefs.ttsVoiceId,
                    moodKey = prefs.ttsMood,
                    onVoiceChange = { id -> scope.launch { app.settings.setTtsVoice(id) } },
                    onMoodChange = { key -> scope.launch { app.settings.setTtsMood(key) } }
                )
            }
        }
    }
}

@Composable
private fun ArticleWebView(
    html: String,
    ttsSentence: String = "",
    onWebView: (WebView) -> Unit = {}
) {
    val textColor = hex(MaterialTheme.colorScheme.onSurface.toArgb())
    val subdued = hex(MaterialTheme.colorScheme.onSurfaceVariant.toArgb())
    val primary = hex(MaterialTheme.colorScheme.primary.toArgb())
    val doc = html
        .replace("__TEXT_COLOR__", textColor)
        .replace("__SUBDUED_COLOR__", subdued)
        .replace("__PRIMARY_COLOR__", primary)

    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.loadsImagesAutomatically = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                onWebView(this)
            }
        },
        update = { web ->
            // 只在文档切换时重载；朗读句变化用 JS 增量高亮，避免整页刷新跳动
            if (web.tag != doc) {
                web.tag = doc
                web.loadDataWithBaseURL(null, doc, "text/html", "UTF-8", null)
            }
            val js = highlightJs(ttsSentence)
            web.evaluateJavascript(js, null)
        },
        modifier = Modifier.fillMaxSize()
    )
}

/** 在 WebView 正文里给当前朗读句加底色（不改结构，仅包一层 span） */
private fun highlightJs(sentence: String): String {
    if (sentence.isBlank()) return "try{window.__ttsClear&&window.__ttsClear()}catch(e){}"
    val q = sentence.trim().take(12)
        .replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ")
    return """
(function(){
  try{
    if(window.__ttsClear) window.__ttsClear();
    var needle='$q';
    var walker=document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
    var n, hit=null;
    while((n=walker.nextNode())){
      var t=(n.nodeValue||'').replace(/\s+/g,'');
      if(t.indexOf(needle.replace(/\s+/g,''))>=0){ hit=n; break; }
    }
    if(!hit) return;
    var p=hit.parentElement;
    if(!p) return;
    var old=p.getAttribute('data-tts-old');
    if(old===null) p.setAttribute('data-tts-old', p.style.background||'');
    p.style.background='rgba(255,196,84,0.28)';
    p.style.borderRadius='6px';
    window.__ttsNode=p;
    var box=p.getBoundingClientRect();
    if(box.top < 24 || box.bottom > window.innerHeight - 24){
      p.scrollIntoView({behavior:'smooth',block:'center'});
    }
    window.__ttsClear=function(){
      if(window.__ttsNode){
        window.__ttsNode.style.background=window.__ttsNode.getAttribute('data-tts-old')||'';
        window.__ttsNode=null;
      }
    };
  }catch(e){}
})();
""".trimIndent()
}

/** 读取 WebView 里「当前可见的第一行 → 文末」的纯文本 */
private fun visibleTailJs(): String = """
(function(){
  try{
    var body=document.body;
    function norm(s){ return (s||'').replace(/\s+/g,' '); }
    var all=document.createRange(); all.selectNodeContents(body);
    var full=norm(all.toString()).trim();
    if(!full) return JSON.stringify({ok:false,text:''});
    function hitAt(y){
      try{
        if(document.caretRangeFromPoint) return document.caretRangeFromPoint(40,y);
        if(document.caretPositionFromPoint){
          var p=document.caretPositionFromPoint(40,y);
          return p?{startContainer:p.offsetNode,startOffset:p.offset}:null;
        }
      }catch(e){}
      return null;
    }
    var hit=null, ys=[24,48,80,120];
    for(var k=0;k<ys.length && !hit;k++) hit=hitAt(ys[k]);
    if(!hit||!hit.startContainer) return JSON.stringify({ok:true,text:full});
    var pre=document.createRange();
    pre.selectNodeContents(body);
    try{ pre.setEnd(hit.startContainer,hit.startOffset); }
    catch(e){ return JSON.stringify({ok:true,text:full}); }
    var before=norm(pre.toString()).trim();
    var cut=0, re=/[。！？!?；;]/g, m;
    while((m=re.exec(before))) cut=m.index+1;
    var text=full.slice(cut).trim();
    return JSON.stringify({ok:true,text:text});
  }catch(e){ return JSON.stringify({ok:false,text:''}); }
})();
""".trimIndent()
private fun hex(argb: Int) = String.format("#%06X", 0xFFFFFF and argb)

private fun textToHtml(text: String): String =
    "<div class=\"tr-text\"><p>" +
        RssParser.escapeHtml(text)
            .replace("\n\n", "</p><p>")
            .replace("\n", "<br>") +
        "</p></div>"

/** 用占位符包一层样式，颜色在 Composable 里按主题替换 */
private fun wrapArticleHtml(body: String) = """
<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>
* { box-sizing: border-box; }
body { color: __TEXT_COLOR__; background: transparent; font-family: -webkit-system-ui, sans-serif;
       font-size: 16px; line-height: 1.75; margin: 0; padding: 4px 2px 32px; overflow-wrap: break-word; }
img { max-width: 100%; height: auto; }
a { color: __PRIMARY_COLOR__; }
pre, code { overflow-x: auto; white-space: pre-wrap; }
.tr-pair { margin-bottom: 20px; padding: 12px; border-radius: 8px;
           background: rgba(127,127,127,0.08); }
.tr-src { color: __SUBDUED_COLOR__; font-size: 14px; line-height: 1.6; margin-bottom: 10px; }
.tr-dst { color: __TEXT_COLOR__; font-size: 16px; line-height: 1.75; }
.tr-text p { margin: 0 0 12px; }
</style></head><body>$body</body></html>
""".trimIndent()
