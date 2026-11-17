package com.latiao.reader.data.tts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Edge TTS 合成引擎（安卓端）。
 * 组合 DRM v2 token + 手写 WebSocket + 音色/氛围配方，输出 MP3 字节。
 *
 * 参考桌面端 engine.js；关键坑：SSML 命名空间必须小写 synthesis（大小写敏感）。
 */
object TtsEngine {

    private const val WSS_BASE = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
    private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val SEC_MS_GEC_VERSION = "2-143.0.3650.75"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    fun buildSsml(voiceShort: String, text: String, mood: TtsVoices.Mood): String {
        // 命名空间必须小写 synthesis（微软服务大小写敏感）
        return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
            "<voice name='$voiceShort'>" +
            "<prosody pitch='${mood.pitch}' rate='${mood.rate}' volume='${mood.volume}'>" +
            escapeXml(text) +
            "</prosody></voice></speak>"
    }

    /** Python date_to_string() 等价：Sun Nov 16 2026 16:05:33 GMT+0000 (Coordinated Universal Time) */
    private fun dateString(): String {
        val fmt = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date()) + " GMT+0000 (Coordinated Universal Time)"
    }

    private fun uuidHex(): String = UUID.randomUUID().toString().replace("-", "")

    /**
     * 合成单段文本 -> MP3 字节（挂 IO 线程池）。
     * @param text 文本
     * @param voiceShort ShortName（如 zh-CN-XiaoxiaoNeural）或音色 id
     * @param moodKey 氛围 key
     */
    suspend fun synthesize(text: String, voiceShort: String, moodKey: String, timeoutMs: Int = 30000): ByteArray =
        withContext(Dispatchers.IO) {
            val voice = if (voiceShort.matches(Regex("^[a-z]{2}-.*"))) voiceShort
                        else TtsVoices.byId(voiceShort).short
            val mood = TtsVoices.mood(moodKey)
            val gec = EdgeDrm.generateSecMsGec(null)
            val muid = uuidHex() // 32 hex 字符
            val url = "$WSS_BASE?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
                "&ConnectionId=${uuidHex()}&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"
            val headers = mapOf(
                "Origin" to "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold",
                "User-Agent" to UA,
                "Pragma" to "no-cache",
                "Cache-Control" to "no-cache",
                "Cookie" to "muid=$muid;"
            )

            suspendCancellableCoroutine { cont ->
                val settled = java.util.concurrent.atomic.AtomicBoolean(false)
                var conn: EdgeWebSocket.Conn? = null
                val audioChunks = java.util.ArrayList<ByteArray>()
                val firstErrRef = java.util.concurrent.atomic.AtomicReference<String?>(null)

                fun settleSuccess() {
                    if (!settled.compareAndSet(false, true)) return
                    val total = audioChunks.sumOf { it.size }
                    if (total < 500) {
                        cont.resumeWithException(Exception(firstErrRef.get() ?: "TTS 未返回音频"))
                    } else {
                        val out = ByteArray(total)
                        var p = 0
                        for (c in audioChunks) { System.arraycopy(c, 0, out, p, c.size); p += c.size }
                        cont.resume(out)
                    }
                    conn?.close()
                }
                fun settleFail(msg: String) {
                    if (!settled.compareAndSet(false, true)) return
                    cont.resumeWithException(Exception(firstErrRef.get() ?: msg))
                }

                val cb = object : EdgeWebSocket.Callbacks {
                    override fun onText(txt: String) {
                        if (txt.contains("turn.end")) {
                            settleSuccess()
                        } else if (Regex("StatusCode\"\\s*:\\s*\\d{3}").containsMatchIn(txt)) {
                            firstErrRef.set(txt.take(200))
                        }
                    }
                    override fun onBinary(data: ByteArray) {
                        if (data.size < 2) return
                        val headerLen = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                        if (headerLen > data.size) return
                        val head = String(data, 2, headerLen, Charsets.ISO_8859_1)
                        val payload = data.copyOfRange(2 + headerLen, data.size)
                        val isAudio = Regex("Path:\\s*([^\\r\\n]+)").find(head)
                            ?.groupValues?.get(1)?.trim() == "audio"
                        if (isAudio && payload.isNotEmpty()) audioChunks.add(payload)
                    }
                    override fun onClose() {
                        if (!settled.compareAndSet(false, true)) return
                        val total = audioChunks.sumOf { it.size }
                        if (total > 500) {
                            val out = ByteArray(total)
                            var p = 0
                            for (c in audioChunks) { System.arraycopy(c, 0, out, p, c.size); p += c.size }
                            cont.resume(out)
                        } else {
                            cont.resumeWithException(Exception(firstErrRef.get() ?: "TTS 连接提前关闭"))
                        }
                    }
                }

                cont.invokeOnCancellation { conn?.close() }

                try {
                    conn = EdgeWebSocket.connect(url, headers, timeoutMs, cb)
                    val ts = dateString()
                    val cfg = "X-Timestamp:$ts\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n" +
                        "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n"
                    val ssml = buildSsml(voice, text, mood)
                    val req = "X-RequestId:${uuidHex()}\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:${ts}Z\r\nPath:ssml\r\n\r\n$ssml"
                    conn!!.sendText(cfg)
                    conn!!.sendText(req)
                } catch (e: Exception) {
                    settleFail(e.message ?: "TTS 连接失败")
                }
            }
        }
}
