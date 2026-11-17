package com.latiao.reader.data.rss

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * AI 翻译仓库（OpenAI-compatible /chat/completions）。
 *
 * 缓存策略（与桌面 / Web 端一致）：
 *   key = sha256(source | targetLang | model)
 *   段落级缓存：命中直接返回并累加 hits，不消耗 token；
 *   每次写入后若条数超过上限，按 createdAt 升序删除最旧的条目（滚动淘汰）。
 */
class TranslationRepository(private val db: RssDatabase) {

    private val dao = db.rssDao()

    suspend fun configured(cfg: TranslateConfig) = cfg.configured

    /** 整篇翻译：标题 + 正文按段落逐段翻译，返回可直接用于三态展示的纯文本（段落以空行分隔） */
    suspend fun translateArticle(
        article: RssArticle,
        cfg: TranslateConfig,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): String {
        require(cfg.configured) { "请先在设置里填写翻译 API" }
        val paragraphs = mutableListOf<String>()
        if (article.title.isNotBlank()) paragraphs += article.title.trim()
        paragraphs += splitParagraphs(article.contentText)
        if (paragraphs.isEmpty()) return ""

        val results = arrayOfNulls<String>(paragraphs.size)
        paragraphs.forEachIndexed { i, p ->
            results[i] = translateParagraph(p, cfg)
            onProgress(i + 1, paragraphs.size)
        }

        val translatedTitle = results[0] ?: ""
        val body = results.drop(1).joinToString("\n\n")
        return when {
            translatedTitle.isBlank() -> body
            body.isBlank() -> translatedTitle
            else -> "$translatedTitle\n\n$body"
        }
    }

    /** 翻译单个段落：命中缓存直接返回 */
    private suspend fun translateParagraph(text: String, cfg: TranslateConfig): String {
        val key = sha256("$text|${cfg.targetLang}|${cfg.model}")
        val cached = dao.cacheGet(key)
        if (cached != null) {
            dao.cacheHit(key)
            return cached.translated
        }

        val body = JSONObject().apply {
            put("model", cfg.model)
            put("temperature", cfg.temperature.toDouble())
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put(
                        "content",
                        "You are a professional translator. Translate the user's text into ${cfg.targetLang}. " +
                            "Output only the translation, preserve paragraph breaks, no explanations."
                    )
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", text)
                })
            })
        }.toString()

        val endpoint = cfg.apiBase.trim().trimEnd('/') + "/chat/completions"
        val res = RssClient.request(
            url = endpoint,
            method = "POST",
            headers = mapOf(
                "Authorization" to "Bearer ${cfg.apiKey}",
                "Content-Type" to "application/json; charset=utf-8"
            ),
            body = body,
            timeoutMs = 60000
        )
        if (res.status !in 200..299) throw IllegalStateException(apiError(res))

        val translated = runCatching {
            JSONObject(res.text)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
                .trim()
        }.getOrElse { throw IllegalStateException("翻译接口返回格式无法解析") }
        if (translated.isBlank()) throw IllegalStateException("翻译接口返回空内容")

        dao.cachePut(
            TranslateCacheEntity(
                key = key,
                source = text,
                targetLang = cfg.targetLang,
                model = cfg.model,
                translated = translated,
                createdAt = System.currentTimeMillis(),
                hits = 0
            )
        )
        // 滚动淘汰：超过上限删除最旧
        val limit = cfg.cacheLimit.coerceIn(50, 5000)
        val count = dao.cacheCount()
        if (count > limit) dao.cacheDeleteOldest(count - limit)

        return translated
    }

    suspend fun cacheCount(): Int = dao.cacheCount()
    suspend fun clearCache() = dao.cacheClear()

    /** 按空行切段；超长段落再按句末标点切分，避免单次请求过大（与桌面端统一为 1200） */
    fun splitParagraphs(text: String, maxLen: Int = 1200): List<String> {
        val paras = text.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotBlank() }
        val out = mutableListOf<String>()
        for (p in paras) {
            if (p.length <= maxLen) {
                out += p
                continue
            }
            val sentences = Regex("(?<=[。！？!?；;])\\s*").split(p).filter { it.isNotBlank() }
            var buf = StringBuilder()
            for (s in sentences) {
                if (buf.isNotEmpty() && buf.length + s.length > maxLen) {
                    out += buf.toString().trim()
                    buf = StringBuilder()
                }
                buf.append(s)
            }
            if (buf.isNotBlank()) out += buf.toString().trim()
        }
        return out
    }

    fun cacheKey(source: String, targetLang: String, model: String): String =
        sha256("$source|$targetLang|$model")

    private fun sha256(s: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun apiError(res: RssClient.HttpResponse): String = try {
        val obj = JSONObject(res.text)
        val msg = obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: obj.optString("message", "").takeIf { it.isNotBlank() }
        if (msg.isNullOrBlank()) "HTTP ${res.status}" else "HTTP ${res.status}: $msg"
    } catch (e: Exception) {
        "HTTP ${res.status}: ${res.text.take(120)}"
    }
}
