package com.latiao.reader.util

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.latiao.reader.data.rss.TranslateConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "reader_settings")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class ReaderFont { SANS, SERIF, MONO }

/** 阅读背景：前四个属于浅色系，后两个属于深色系 */
enum class ReaderBg { WHITE, PAPER, GREEN, GRAY, DARK, BLACK }

/**
 * 翻页方式。上下拖动（滚动）在任何模式下都可用，这里控制的是额外的翻页手势。
 * - SCROLL ：只上下拖动
 * - SWIPE  ：左右滑动翻页
 * - TAP    ：点击屏幕左/右半部分翻页
 * - BOTH   ：左右滑动 + 点击左右半屏，全开
 */
enum class PageMode { SCROLL, SWIPE, TAP, BOTH }

data class ReaderPrefs(
    val fontSize: Float = 18f,
    val lineSpacing: Float = 1.6f,
    val font: ReaderFont = ReaderFont.SANS,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val readerBg: ReaderBg = ReaderBg.WHITE,
    val autoOpenLast: Boolean = true,
    val keepScreenOn: Boolean = false,
    /** 重力感应自动横竖屏（不受系统「自动旋转」开关影响） */
    val autoRotate: Boolean = true,
    /** 悬浮球开关 */
    val floatingBall: Boolean = true,
    /** 悬浮球位置比例 0..1（相对可用区域，横竖屏自适应） */
    val ballX: Float = 1f,
    val ballY: Float = 0.62f,
    /** 翻页方式 */
    val pageMode: PageMode = PageMode.BOTH,

    // ---- RSS / AI 翻译配置 ----
    val translateEnabled: Boolean = false,
    val translateApiBase: String = "https://api.openai.com/v1",
    val translateApiKey: String = "",
    val translateModel: String = "gpt-4o-mini",
    val translateTargetLang: String = "简体中文",
    val translateTemperature: Float = 0.2f,
    /** 翻译缓存上限，50..5000 */
    val translateCacheLimit: Int = 500,

    // ---- 语音朗读配置 ----
    /** 选中的音色 id */
    val ttsVoiceId: String = "xiaoxiao",
    /** 氛围配方 key */
    val ttsMood: String = "intimate",
    /** 音频缓存上限，50..2000 */
    val ttsCacheLimit: Int = 300,

    // ---- RSS 订阅自动刷新配置 ----
    /** 刷新模式：manual（仅手动） / onopen（打开时补刷） / scheduled（每天定时） */
    val rssRefreshMode: String = "manual",
    /** onopen 模式：距上次刷新超过多少小时才补刷，1..72 */
    val rssRefreshHours: Int = 6,
    /** scheduled 模式：时间点 CSV（HH:mm，逗号分隔，最多 8 个），如 "08:00,20:00" */
    val rssRefreshTimes: String = "08:00,20:00",
    /** 上次成功自动刷新的时间戳（毫秒），运行时数据 */
    val rssAutoLastAt: Long = 0L,

    // ---- 劝学激励 ----
    /** 劝学提醒开关：距上次读书 12h 后白天推送一句诗；勋章统计始终进行 */
    val motivationEnabled: Boolean = true,

    // ---- 界面主题（v3）----
    /** Windows Phone 8 标准 20 色强调色（#RRGGBB） */
    val accent: String = "#0050EF",

    /** WP10 动态磁贴：封面 / 头条磁贴自动翻面与轮播 */
    val liveTiles: Boolean = true
) {
    fun toTranslateConfig() = TranslateConfig(
        enabled = translateEnabled,
        apiBase = translateApiBase,
        apiKey = translateApiKey,
        model = translateModel,
        targetLang = translateTargetLang,
        temperature = translateTemperature,
        cacheLimit = translateCacheLimit
    )
}

class ReaderSettings(private val context: Context) {

    private object Keys {
        val FONT_SIZE = floatPreferencesKey("font_size")
        val LINE_SPACING = floatPreferencesKey("line_spacing")
        val FONT = stringPreferencesKey("font")
        val THEME = stringPreferencesKey("theme_mode")
        val BG = stringPreferencesKey("reader_bg")
        val AUTO_OPEN = booleanPreferencesKey("auto_open_last")
        val KEEP_ON = booleanPreferencesKey("keep_screen_on")
        val AUTO_ROTATE = booleanPreferencesKey("auto_rotate")
        val FLOATING_BALL = booleanPreferencesKey("floating_ball")
        val BALL_X = floatPreferencesKey("ball_x")
        val BALL_Y = floatPreferencesKey("ball_y")
        val PAGE_MODE = stringPreferencesKey("page_mode")
        val TR_ENABLED = booleanPreferencesKey("translate_enabled")
        val TR_API_BASE = stringPreferencesKey("translate_api_base")
        val TR_API_KEY = stringPreferencesKey("translate_api_key")
        val TR_MODEL = stringPreferencesKey("translate_model")
        val TR_TARGET = stringPreferencesKey("translate_target_lang")
        val TR_TEMP = floatPreferencesKey("translate_temperature")
        val TR_CACHE_LIMIT = intPreferencesKey("translate_cache_limit")
        val TTS_VOICE = stringPreferencesKey("tts_voice_id")
        val TTS_MOOD = stringPreferencesKey("tts_mood")
        val TTS_CACHE_LIMIT = intPreferencesKey("tts_cache_limit")
        val RSS_REFRESH_MODE = stringPreferencesKey("rss_refresh_mode")
        val RSS_REFRESH_HOURS = intPreferencesKey("rss_refresh_hours")
        val RSS_REFRESH_TIMES = stringPreferencesKey("rss_refresh_times")
        val RSS_AUTO_LAST_AT = longPreferencesKey("rss_auto_last_at")
        val MOTIVATION_ENABLED = booleanPreferencesKey("motivation_enabled")
        val ACCENT = stringPreferencesKey("accent_color")
        val LIVE_TILES = booleanPreferencesKey("live_tiles")
    }

    val prefs: Flow<ReaderPrefs> = context.settingsDataStore.data.map { p ->
        ReaderPrefs(
            fontSize = p[Keys.FONT_SIZE] ?: 18f,
            lineSpacing = p[Keys.LINE_SPACING] ?: 1.6f,
            font = runCatching { ReaderFont.valueOf(p[Keys.FONT] ?: "") }.getOrDefault(ReaderFont.SANS),
            themeMode = runCatching { ThemeMode.valueOf(p[Keys.THEME] ?: "") }.getOrDefault(ThemeMode.SYSTEM),
            readerBg = runCatching { ReaderBg.valueOf(p[Keys.BG] ?: "") }.getOrDefault(ReaderBg.WHITE),
            autoOpenLast = p[Keys.AUTO_OPEN] ?: true,
            keepScreenOn = p[Keys.KEEP_ON] ?: false,
            autoRotate = p[Keys.AUTO_ROTATE] ?: true,
            floatingBall = p[Keys.FLOATING_BALL] ?: true,
            ballX = p[Keys.BALL_X] ?: 1f,
            ballY = p[Keys.BALL_Y] ?: 0.62f,
            pageMode = runCatching { PageMode.valueOf(p[Keys.PAGE_MODE] ?: "") }.getOrDefault(PageMode.BOTH),
            translateEnabled = p[Keys.TR_ENABLED] ?: false,
            translateApiBase = p[Keys.TR_API_BASE] ?: "https://api.openai.com/v1",
            translateApiKey = p[Keys.TR_API_KEY] ?: "",
            translateModel = p[Keys.TR_MODEL] ?: "gpt-4o-mini",
            translateTargetLang = p[Keys.TR_TARGET] ?: "简体中文",
            translateTemperature = p[Keys.TR_TEMP] ?: 0.2f,
            translateCacheLimit = p[Keys.TR_CACHE_LIMIT] ?: 500,
            ttsVoiceId = p[Keys.TTS_VOICE] ?: "xiaoxiao",
            ttsMood = p[Keys.TTS_MOOD] ?: "intimate",
            ttsCacheLimit = p[Keys.TTS_CACHE_LIMIT] ?: 300,
            rssRefreshMode = p[Keys.RSS_REFRESH_MODE] ?: "manual",
            rssRefreshHours = p[Keys.RSS_REFRESH_HOURS] ?: 6,
            rssRefreshTimes = p[Keys.RSS_REFRESH_TIMES] ?: "08:00,20:00",
            rssAutoLastAt = p[Keys.RSS_AUTO_LAST_AT] ?: 0L,
            motivationEnabled = p[Keys.MOTIVATION_ENABLED] ?: true,
            accent = p[Keys.ACCENT] ?: "#0050EF",
            liveTiles = p[Keys.LIVE_TILES] ?: true
        )
    }

    suspend fun setFontSize(v: Float) = edit { it[Keys.FONT_SIZE] = v }
    suspend fun setLineSpacing(v: Float) = edit { it[Keys.LINE_SPACING] = v }
    suspend fun setFont(v: ReaderFont) = edit { it[Keys.FONT] = v.name }
    suspend fun setThemeMode(v: ThemeMode) = edit { it[Keys.THEME] = v.name }
    suspend fun setReaderBg(v: ReaderBg) = edit { it[Keys.BG] = v.name }
    suspend fun setAutoOpenLast(v: Boolean) = edit { it[Keys.AUTO_OPEN] = v }
    suspend fun setKeepScreenOn(v: Boolean) = edit { it[Keys.KEEP_ON] = v }
    suspend fun setAutoRotate(v: Boolean) = edit { it[Keys.AUTO_ROTATE] = v }
    suspend fun setFloatingBall(v: Boolean) = edit { it[Keys.FLOATING_BALL] = v }
    suspend fun setBallPosition(x: Float, y: Float) = edit {
        it[Keys.BALL_X] = x.coerceIn(0f, 1f)
        it[Keys.BALL_Y] = y.coerceIn(0f, 1f)
    }
    suspend fun setPageMode(v: PageMode) = edit { it[Keys.PAGE_MODE] = v.name }

    suspend fun setTranslateEnabled(v: Boolean) = edit { it[Keys.TR_ENABLED] = v }
    suspend fun setTranslateApiBase(v: String) = edit { it[Keys.TR_API_BASE] = v }
    suspend fun setTranslateApiKey(v: String) = edit { it[Keys.TR_API_KEY] = v }
    suspend fun setTranslateModel(v: String) = edit { it[Keys.TR_MODEL] = v }
    suspend fun setTranslateTargetLang(v: String) = edit { it[Keys.TR_TARGET] = v }
    suspend fun setTranslateTemperature(v: Float) = edit { it[Keys.TR_TEMP] = v }
    suspend fun setTranslateCacheLimit(v: Int) = edit { it[Keys.TR_CACHE_LIMIT] = v.coerceIn(50, 5000) }

    suspend fun setTtsVoice(v: String) = edit { it[Keys.TTS_VOICE] = v }
    suspend fun setTtsMood(v: String) = edit { it[Keys.TTS_MOOD] = v }
    suspend fun setTtsCacheLimit(v: Int) = edit { it[Keys.TTS_CACHE_LIMIT] = v.coerceIn(50, 2000) }

    suspend fun setRssRefreshMode(v: String) = edit { it[Keys.RSS_REFRESH_MODE] = v }
    suspend fun setRssRefreshHours(v: Int) = edit { it[Keys.RSS_REFRESH_HOURS] = v.coerceIn(1, 72) }
    suspend fun setRssRefreshTimes(v: String) = edit { it[Keys.RSS_REFRESH_TIMES] = v }
    suspend fun setRssAutoLastAt(v: Long) = edit { it[Keys.RSS_AUTO_LAST_AT] = v }

    suspend fun setMotivationEnabled(v: Boolean) = edit { it[Keys.MOTIVATION_ENABLED] = v }

    suspend fun setAccent(hex: String) = edit { it[Keys.ACCENT] = hex }
    suspend fun setLiveTiles(v: Boolean) = edit { it[Keys.LIVE_TILES] = v }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        context.settingsDataStore.edit { block(it) }
    }
}
