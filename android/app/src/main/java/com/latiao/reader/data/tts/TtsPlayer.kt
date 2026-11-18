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
import java.util.concurrent.ConcurrentHashMap

/**
 * 朗读控制器（全局单例）。UI 只需与其交互。
 * 负责：文本分句 -> 后台预合成 -> MediaPlayer 顺序播放。
 * 状态通过 StateFlow 暴露，Compose 直接 collect。
 *
 * 流畅性：一次 TTS 合成是一次完整的网络往返，若播完一句才请求下一句，
 * 句间必然出现「合成中」的停顿。这里让一个后台协程提前把后面 AHEAD 句
 * 合成好放进缓冲，播放循环只从本地缓冲取，只有首句或缓冲耗尽才需要等。
 *
 * 面板收起（hide）不清空队列与位置，重新打开时从当前句继续朗读。
 */
class TtsPlayer(private val context: Context) {

    data class State(
        val speaking: Boolean = false,
        val paused: Boolean = false,
        /** 仅首句 / 缓冲未就绪时为 true，正常播放期间始终为 false */
        val loading: Boolean = false,
        val index: Int = 0,
        val total: Int = 0,
        /** 当前正在朗读的整句文本，UI 据此高亮正文并自动跟随 */
        val currentText: String = "",
        /** 面板已收起但会话仍在（可续播） */
        val hidden: Boolean = false,
        val error: String = ""
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val cache = TtsCache(context)
    private var player: MediaPlayer? = null
    private var job: Job? = null
    private var prefetchJob: Job? = null

    @Volatile private var segments: List<String> = emptyList()
    @Volatile private var cursor = 0
    private var voiceShort = "zh-CN-XiaoxiaoNeural"
    private var moodKey = "intimate"
    private var cacheLimit = 500
    private var sourceKey = ""

    /** 预合成缓冲：index -> mp3 字节；index -> 失败原因 */
    private val audioBuffer = ConcurrentHashMap<Int, ByteArray>()
    private val audioFailed = ConcurrentHashMap<Int, String>()
    @Volatile private var sessionId = 0
    private val AHEAD = 4

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun configure(voice: String, mood: String, cacheLimit: Int) {
        val changed = voice != voiceShort || mood != moodKey || cacheLimit != this.cacheLimit
        this.voiceShort = voice
        this.moodKey = mood
        this.cacheLimit = cacheLimit
        if (!changed || segments.isEmpty()) return
        // 音色/氛围变了，缓冲里的音频参数不符，作废并从当前句重开
        audioBuffer.clear()
        audioFailed.clear()
        sessionId++
        prefetchJob?.cancel()
        job?.cancel()
        if (_state.value.paused && !_state.value.hidden) {
            // 暂停中换音色：不自动续播，释放播放器但保留位置；恢复时重建循环
            try { player?.stop(); player?.release() } catch (e: Exception) {}
            player = null
            _state.value = _state.value.copy(speaking = false, paused = true, loading = false)
            return
        }
        if (_state.value.speaking || _state.value.hidden) {
            val token = sessionId
            startPrefetch(token)
            job = scope.launch { playLoop(token) }
        }
    }

    /** 同一内容才允许续播；换书/换章必须重新开始 */
    fun hasSession(key: String? = null): Boolean {
        if (key != null && sourceKey.isNotEmpty() && key != sourceKey) return false
        return segments.isNotEmpty() && cursor < segments.size
    }
    fun currentText(): String = segments.getOrNull(cursor).orEmpty()

    /** 开始朗读一段文本（自动分句），同时启动后台预合成 */
    fun speak(text: String, key: String = text.take(120)) {
        stop()
        val mood = TtsVoices.mood(moodKey)
        val parts = splitText(text, mood.maxLen)
        if (parts.isEmpty()) return
        sessionId++
        sourceKey = key
        segments = parts
        cursor = 0
        audioBuffer.clear()
        audioFailed.clear()
        _state.value = State(
            speaking = true, index = 0, total = parts.size,
            currentText = parts.firstOrNull().orEmpty()
        )
        val token = sessionId
        startPrefetch(token)
        job = scope.launch { playLoop(token) }
    }

    /** 后台把播放窗口内缺的句子提前合成好（串行，避免同时开多条连接） */
    private fun startPrefetch(token: Int) {
        if (prefetchJob?.isActive == true) return
        prefetchJob = scope.launch(Dispatchers.IO) {
            while (token == sessionId && isActive) {
                val segs = segments
                val end = minOf(segs.size, cursor + AHEAD)
                val next = (cursor until end).firstOrNull {
                    !audioBuffer.containsKey(it) && !audioFailed.containsKey(it)
                }
                if (next == null) {
                    if (cursor >= segs.size) break
                    delay(60)
                    continue
                }
                try {
                    val bytes = synthesizeOne(segs[next])
                    if (token == sessionId) audioBuffer[next] = bytes
                } catch (e: Exception) {
                    if (token == sessionId) audioFailed[next] = e.message ?: "合成失败"
                }
            }
        }
    }

    private suspend fun synthesizeOne(text: String): ByteArray {
        val cached = withContext(Dispatchers.IO) { cache.get(text, voiceShort, moodKey) }
        if (cached != null) return cached
        val bytes = withContext(Dispatchers.IO) { TtsEngine.synthesize(text, voiceShort, moodKey) }
        withContext(Dispatchers.IO) {
            cache.put(text, voiceShort, moodKey, bytes)
            cache.enforceLimit(cacheLimit)
        }
        return bytes
    }

    /** 等某句进入缓冲；只有这里才会短暂显示「准备中」 */
    private suspend fun awaitAudio(i: Int, token: Int): ByteArray? {
        var waited = 0L
        var shown = false
        while (token == sessionId && scope.isActive && waited < 30000) {
            audioBuffer[i]?.let { return it }
            audioFailed[i]?.let { return null }
            if (!shown) {
                _state.value = _state.value.copy(loading = true)
                shown = true
            }
            delay(30)
            waited += 30
        }
        return null
    }

    /** 逐段播放循环：正常情况只从缓冲取，不等网络 */
    private suspend fun playLoop(token: Int) {
        while (token == sessionId && cursor < segments.size && scope.isActive) {
            val i = cursor
            val text = segments[i]
            _state.value = _state.value.copy(
                index = i, total = segments.size,
                currentText = text, loading = false, error = "",
                speaking = true, paused = false, hidden = false
            )
            val mp3 = awaitAudio(i, token)
            if (mp3 == null) {
                if (token != sessionId) break
                _state.value = _state.value.copy(
                    error = audioFailed[i] ?: "合成失败", loading = false
                )
                cursor++
                delay(150)
                continue
            }
            if (token != sessionId || !scope.isActive) break

            val played = withContext(Dispatchers.Main) { playBytes(mp3) }
            if (token != sessionId || !scope.isActive) break
            if (!played) break
            cursor++
            audioBuffer.remove(i)               // 播完即释放，长时间听书不占内存
            // 氛围配方里的句间留白（贴耳低语），期间后台仍在预合成，不是网络等待
            val gap = TtsVoices.mood(moodKey).gapMs
            if (gap > 0 && cursor < segments.size) delay(gap)
        }
        if (token == sessionId && scope.isActive) {
            _state.value = _state.value.copy(
                speaking = false, loading = false, index = cursor,
                total = segments.size, currentText = ""
            )
        }
    }

    /** 播放一段 mp3，返回是否被完整播放（false 表示被打断/stop） */
    private suspend fun playBytes(bytes: ByteArray): Boolean = suspendCancellableCoroutineSafe { cont ->
        try {
            val mp = MediaPlayer()
            player = mp
            val tmp = java.io.File(context.cacheDir, "tts_play_${System.currentTimeMillis()}.mp3")
            tmp.writeBytes(bytes)
            mp.setDataSource(tmp.absolutePath)
            mp.setOnPreparedListener {
                _state.value = _state.value.copy(loading = false)
                try { mp.start() } catch (e: Exception) { tmp.delete(); cont(false) }
            }
            mp.setOnCompletionListener {
                tmp.delete()
                cont(true)
            }
            mp.setOnErrorListener { _, _, _ ->
                tmp.delete()
                cont(false)
                true
            }
            mp.prepareAsync()                  // 异步 prepare，不阻塞主线程
        } catch (e: Exception) {
            _state.value = _state.value.copy(error = e.message ?: "播放失败", loading = false)
            cont(false)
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

    /** 从当前句继续朗读（面板重开时调用，不回到开头） */
    fun resumeFrom() {
        if (!hasSession()) return
        _state.value = _state.value.copy(speaking = true, paused = false, hidden = false, loading = false)
        if (job?.isActive != true) {
            sessionId++
            prefetchJob?.cancel()
            val token = sessionId
            startPrefetch(token)
            job = scope.launch { playLoop(token) }
        }
    }

    /** 只收起面板：暂停并保留队列、位置与已合成音频 */
    fun hide() {
        prefetchJob?.cancel()
        job?.cancel()
        job = null
        try { player?.stop(); player?.release() } catch (e: Exception) {}
        player = null
        _state.value = _state.value.copy(
            speaking = false, paused = true, hidden = true, loading = false,
            currentText = currentText()
        )
    }

    fun pause() {
        try { player?.pause(); _state.value = _state.value.copy(paused = true, speaking = false) } catch (e: Exception) {}
    }

    fun resume() {
        if (!hasSession()) { resumeFrom(); return }
        // 暂停时若播放器已被作废旧缓冲（例如切换音色），从当前句重建循环继续读
        if (_state.value.hidden || player == null || job?.isActive != true) { resumeFrom(); return }
        try { player?.start(); _state.value = _state.value.copy(paused = false, speaking = true) } catch (e: Exception) {}
    }

    /** 跳转后重启循环，避免旧 continuation 挂死，同时刷新高亮 */
    private fun restartFrom(newCursor: Int) {
        val clamped = newCursor.coerceIn(0, (segments.size - 1).coerceAtLeast(0))
        job?.cancel()
        prefetchJob?.cancel()
        try { player?.stop(); player?.release() } catch (e: Exception) {}
        player = null
        cursor = clamped
        audioFailed.clear()
        sessionId++
        _state.value = _state.value.copy(
            index = clamped, currentText = currentText(),
            speaking = true, paused = false, hidden = false, loading = false
        )
        val token = sessionId
        startPrefetch(token)
        job = scope.launch { playLoop(token) }
    }

    fun skipNext() { if (cursor + 1 < segments.size) restartFrom(cursor + 1) }
    fun skipPrev() { if (cursor > 0) restartFrom(cursor - 1) }

    fun stop() {
        sessionId++
        job?.cancel()
        prefetchJob?.cancel()
        job = null
        prefetchJob = null
        try { player?.stop(); player?.release() } catch (e: Exception) {}
        player = null
        audioBuffer.clear()
        audioFailed.clear()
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
