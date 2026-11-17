package com.latiao.reader.data.tts

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 朗读控制器（全局单例）。UI 只需与其交互。
 * 负责：文本分句 -> 逐段合成（命中缓存不重复合成）-> MediaPlayer 顺序播放。
 * 状态通过 StateFlow 暴露，Compose 直接 collect。
 *
 * 面板收起（hide）不清空队列与位置，重新打开时从当前句继续朗读。
 */
class TtsPlayer(private val context: Context) {

    data class State(
        val speaking: Boolean = false,
        val paused: Boolean = false,
        val loading: Boolean = false,
        val index: Int = 0,
        val total: Int = 0,
        /** 当前正在朗读的整句文本，UI 据此高亮正文并定位 */
        val currentText: String = "",
        /** 面板已收起但会话仍在（可续播） */
        val hidden: Boolean = false,
        val error: String = ""
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val cache = TtsCache(context)
    private var player: MediaPlayer? = null
    private var job: Job? = null
    private var segments: List<String> = emptyList()
    private var cursor = 0
    private var voiceShort = "zh-CN-XiaoxiaoNeural"
    private var moodKey = "intimate"
    private var cacheLimit = 500
    private var sourceKey = ""

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun configure(voice: String, mood: String, cacheLimit: Int) {
        this.voiceShort = voice
        this.moodKey = mood
        this.cacheLimit = cacheLimit
    }

    /** 同一内容才允许续播；换书/换章必须重新开始 */
    fun hasSession(key: String? = null): Boolean {
        if (key != null && sourceKey.isNotEmpty() && key != sourceKey) return false
        return segments.isNotEmpty() && cursor < segments.size
    }
    fun currentText(): String = segments.getOrNull(cursor).orEmpty()

    /** 开始朗读一段文本（自动分句） */
    fun speak(text: String, key: String = text.take(120)) {
        stop()
        val mood = TtsVoices.mood(moodKey)
        val parts = splitText(text, mood.maxLen)
        if (parts.isEmpty()) return
        sourceKey = key
        segments = parts
        cursor = 0
        _state.value = State(
            speaking = true, index = 0, total = parts.size,
            currentText = parts.firstOrNull().orEmpty()
        )
        job = scope.launch { playLoop() }
    }

    /** 从当前句继续朗读（面板重开时调用，不回到开头） */
    fun resumeFrom() {
        if (!hasSession()) return
        val wasHidden = _state.value.hidden || _state.value.paused
        _state.value = _state.value.copy(speaking = true, paused = false, hidden = false)
        if (wasHidden || job?.isActive != true) {
            job?.cancel()
            job = scope.launch { playLoop() }
        }
    }

    /** 只收起面板：暂停并保留队列/位置，下次 resumeFrom 继续 */
    fun hide() {
        job?.cancel()
        job = null
        try { player?.stop(); player?.release() } catch (e: Exception) {}
        player = null
        _state.value = _state.value.copy(
            speaking = false, paused = true, hidden = true,
            currentText = currentText()
        )
    }

    /** 逐段播放循环 */
    private suspend fun playLoop() {
        while (cursor < segments.size && scope.isActive) {
            val text = segments[cursor]
            _state.value = _state.value.copy(
                index = cursor, total = segments.size,
                currentText = text, loading = true, error = "",
                speaking = true, paused = false, hidden = false
            )
            val mp3 = try {
                val cached = cache.get(text, voiceShort, moodKey)
                if (cached != null) cached
                else {
                    val bytes = TtsEngine.synthesize(text, voiceShort, moodKey)
                    cache.put(text, voiceShort, moodKey, bytes)
                    cache.enforceLimit(cacheLimit)
                    bytes
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: "合成失败", loading = false)
                cursor++
                delay(150)
                continue
            }
            if (!scope.isActive) break

            val played = withContext(Dispatchers.Main) { playBytes(mp3) }
            if (!scope.isActive) break
            if (played) {
                cursor++
                // 氛围配方里的句间留白，制造贴耳低语般的停顿感
                val gap = TtsVoices.mood(moodKey).gapMs
                if (gap > 0 && cursor < segments.size) delay(gap)
            } else break
        }
        if (scope.isActive) {
            _state.value = _state.value.copy(
                speaking = false, loading = false, index = cursor,
                total = segments.size, currentText = ""
            )
        }
    }

    /** 播放一段 mp3，返回是否被完整播放（false 表示被打断/stop） */
    private suspend fun playBytes(bytes: ByteArray): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutineSafe { cont ->
            try {
                val mp = MediaPlayer()
                player = mp
                val tmp = java.io.File(context.cacheDir, "tts_play_${System.currentTimeMillis()}.mp3")
                tmp.writeBytes(bytes)
                mp.setDataSource(tmp.absolutePath)
                mp.prepare()
                _state.value = _state.value.copy(loading = false)
                mp.setOnCompletionListener {
                    tmp.delete()
                    cont(true)
                }
                mp.setOnErrorListener { _, _, _ ->
                    tmp.delete()
                    cont(false)
                    true
                }
                mp.start()
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message ?: "播放失败", loading = false)
                cont(false)
            }
        }
    }

    /** 一个可取消的 continuation 包装（简化：把 resume 存在 lambda，取消时 stop） */
    private suspend fun <T> suspendCancellableCoroutineSafe(block: ((T) -> Unit) -> Unit): T =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            var done = false
            val resume: (T) -> Unit = { v ->
                if (!done) { done = true; if (cont.isActive) cont.resumeWith(Result.success(v)) }
            }
            cont.invokeOnCancellation {
                done = true
                try { player?.stop() } catch (e: Exception) {}
                try { player?.release() } catch (e: Exception) {}
                player = null
            }
            block(resume)
        }

    fun pause() {
        try { player?.pause(); _state.value = _state.value.copy(paused = true, speaking = false) } catch (e: Exception) {}
    }

    fun resume() {
        if (!hasSession()) { resumeFrom(); return }
        if (_state.value.hidden) { resumeFrom(); return }
        try { player?.start(); _state.value = _state.value.copy(paused = false, speaking = true) } catch (e: Exception) {}
    }

    /** 跳转后重启循环，避免旧 continuation 挂死，同时刷新高亮 */
    private fun restartFrom(newCursor: Int) {
        val clamped = newCursor.coerceIn(0, (segments.size - 1).coerceAtLeast(0))
        job?.cancel()
        try { player?.stop(); player?.release() } catch (e: Exception) {}
        player = null
        cursor = clamped
        _state.value = _state.value.copy(
            index = clamped, currentText = currentText(),
            speaking = true, paused = false, hidden = false, loading = true
        )
        job = scope.launch { playLoop() }
    }

    fun skipNext() { if (cursor + 1 < segments.size) restartFrom(cursor + 1) }
    fun skipPrev() { if (cursor > 0) restartFrom(cursor - 1) }

    fun stop() {
        job?.cancel()
        job = null
        try { player?.stop(); player?.release() } catch (e: Exception) {}
        player = null
        segments = emptyList()
        cursor = 0
        sourceKey = ""
        _state.value = State()
    }

    fun isSpeaking(): Boolean = _state.value.speaking
    suspend fun cacheCount() = cache.count()
    suspend fun clearCache() = cache.clear()

    /** 按句末标点分句，单段上限由氛围配方决定 */
    fun splitText(text: String, maxLen: Int = 180): List<String> {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return emptyList()
        val parts = cleaned.split(Regex("(?<=[。！？!?；;])")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        var cur = ""
        for (s in parts) {
            if ((cur + s).length > maxLen && cur.isNotEmpty()) { out.add(cur); cur = s }
            else cur += s
        }
        if (cur.isNotEmpty()) out.add(cur)
        val final = mutableListOf<String>()
        for (p in out) {
            if (p.length <= maxLen) final.add(p)
            else {
                var i = 0
                while (i < p.length) { final.add(p.substring(i, minOf(i + maxLen, p.length))); i += maxLen }
            }
        }
        return final
    }
}
