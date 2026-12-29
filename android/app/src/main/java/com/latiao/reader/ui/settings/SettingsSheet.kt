package com.latiao.reader.ui.settings
import com.latiao.reader.ui.theme.bouncyClickable
import com.latiao.reader.ui.theme.PressTextButton
import com.latiao.reader.ui.theme.PressFilterChip

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import com.latiao.reader.ui.common.MetroSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.Manifest
import android.os.Build
import com.latiao.reader.ReaderApplication
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.isDarkBg
import com.latiao.reader.ui.theme.label
import com.latiao.reader.ui.theme.paletteOf
import com.latiao.reader.util.MotivationManager
import com.latiao.reader.util.NotificationHelper
import com.latiao.reader.util.PageMode
import com.latiao.reader.util.ReaderBg
import com.latiao.reader.util.ReaderFont
import com.latiao.reader.util.ReaderPrefs
import com.latiao.reader.util.ReaderSettings
import com.latiao.reader.util.RssAutoRefresh
import com.latiao.reader.util.ThemeMode
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPage(settings: ReaderSettings, modifier: Modifier = Modifier) {
    val c = LocalMetroColors.current
    val prefs by settings.prefs.collectAsState(initial = ReaderPrefs())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApplication

    // 劝学提醒需要通知权限（Android 13+），开启时申请一次，拒绝则静默不推
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 拒绝也能正常读书，只是不推送 */ }

    var fontSize by remember(prefs.fontSize) { mutableFloatStateOf(prefs.fontSize) }
    var lineSpacing by remember(prefs.lineSpacing) { mutableFloatStateOf(prefs.lineSpacing) }

    // 翻译设置：输入用本地状态，失焦时写回，避免每次按键都动 DataStore
    var apiBase by remember(prefs.translateApiBase) { mutableStateOf(prefs.translateApiBase) }
    var apiKey by remember(prefs.translateApiKey) { mutableStateOf(prefs.translateApiKey) }
    var model by remember(prefs.translateModel) { mutableStateOf(prefs.translateModel) }
    var targetLang by remember(prefs.translateTargetLang) { mutableStateOf(prefs.translateTargetLang) }
    var cacheLimit by remember(prefs.translateCacheLimit) { mutableFloatStateOf(prefs.translateCacheLimit.toFloat()) }
    var showKey by remember { mutableStateOf(false) }
    var cacheCount by remember { mutableStateOf(-1) }
    LaunchedEffect(Unit) { cacheCount = app.rss.translateCacheCount() }

    // RSS 自动刷新设置：时间点输入用本地状态，失焦写回
    var refreshTimes by remember(prefs.rssRefreshTimes) { mutableStateOf(prefs.rssRefreshTimes) }

    // 语音朗读设置
    var ttsCacheCount by remember { mutableStateOf(-1) }
    LaunchedEffect(Unit) { ttsCacheCount = app.tts.cacheCount() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.background)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
            Text("阅读设置", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(16.dp))

            // 字号
            Text("字号  ${fontSize.toInt()} sp", style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("A", fontSize = 14.sp, fontFamily = fontFamilyOf(prefs.font))
                Slider(
                    value = fontSize,
                    onValueChange = { fontSize = it },
                    valueRange = 14f..32f,
                    steps = 17,
                    modifier = Modifier.weight(1f),
                    onValueChangeFinished = { scope.launch { settings.setFontSize(fontSize) } }
                )
                Text("A", fontSize = 26.sp, fontFamily = fontFamilyOf(prefs.font))
            }

            Spacer(Modifier.height(12.dp))

            // 行距
            Text("行距  ${String.format("%.1f", lineSpacing)} 倍", style = MaterialTheme.typography.titleSmall)
            Slider(
                value = lineSpacing,
                onValueChange = { lineSpacing = it },
                valueRange = 1.1f..2.4f,
                steps = 12,
                modifier = Modifier.fillMaxWidth(),
                onValueChangeFinished = { scope.launch { settings.setLineSpacing(lineSpacing) } }
            )

            Spacer(Modifier.height(12.dp))

            // 字体
            Text("字体", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReaderFont.entries.forEach { f ->
                    PressFilterChip(
                        selected = prefs.font == f,
                        onClick = { scope.launch { settings.setFont(f) } },
                        label = {
                            Text(
                                when (f) {
                                    ReaderFont.SANS -> "黑体"
                                    ReaderFont.SERIF -> "宋体"
                                    ReaderFont.MONO -> "等宽"
                                },
                                fontFamily = fontFamilyOf(f)
                            )
                        }
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 翻页方式
            Text("翻页方式", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(
                "上下拖动滚动始终可用；这里选的是额外的翻页手势",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PageMode.entries.forEach { m ->
                    PressFilterChip(
                        selected = prefs.pageMode == m,
                        onClick = { scope.launch { settings.setPageMode(m) } },
                        label = {
                            Text(
                                when (m) {
                                    PageMode.SCROLL -> "仅上下拖动"
                                    PageMode.SWIPE -> "左右滑动"
                                    PageMode.TAP -> "点击左右半屏"
                                    PageMode.BOTH -> "滑动 + 点击"
                                }
                            )
                        }
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 主题
            Text("外观", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { m ->
                    PressFilterChip(
                        selected = prefs.themeMode == m,
                        onClick = {
                            scope.launch {
                                settings.setThemeMode(m)
                                when (m) {
                                    ThemeMode.DARK -> if (!prefs.readerBg.isDarkBg()) settings.setReaderBg(ReaderBg.DARK)
                                    ThemeMode.LIGHT -> if (prefs.readerBg.isDarkBg()) settings.setReaderBg(ReaderBg.WHITE)
                                    ThemeMode.SYSTEM -> Unit
                                }
                            }
                        },
                        label = {
                            Text(
                                when (m) {
                                    ThemeMode.SYSTEM -> "跟随系统"
                                    ThemeMode.LIGHT -> "浅色"
                                    ThemeMode.DARK -> "深色"
                                }
                            )
                        }
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // WP10 动态磁贴开关
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("动态磁贴", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "封面 / 头条磁贴自动翻面与轮播",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                PressFilterChip(
                    selected = prefs.liveTiles,
                    onClick = { scope.launch { settings.setLiveTiles(!prefs.liveTiles) } },
                    label = { Text(if (prefs.liveTiles) "开" else "关") }
                )
            }

            Spacer(Modifier.height(16.dp))

            // 主题色：Windows Phone 标准 20 色强调色板
            Text("主题色（Windows Phone 标准 20 色）", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(
                "强调色用于磁贴、Pivot 选中态、按钮与重点文字",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            com.latiao.reader.data.collections.Wp8Palette.COLORS.chunked(10).forEach { rowItems ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowItems.forEach { entry ->
                        val selected = prefs.accent.equals(entry.hex, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .background(com.latiao.reader.ui.theme.MetroPalette.parseHex(entry.hex))
                                .then(
                                    if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onBackground)
                                    else Modifier
                                )
                                .bouncyClickable { scope.launch { settings.setAccent(entry.hex) } }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            Spacer(Modifier.height(12.dp))

            // 阅读背景
            Text("阅读背景", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ReaderBg.entries.forEach { bg ->
                    val palette = paletteOf(bg)
                    val selected = prefs.readerBg == bg
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(palette.background)
                                .then(
                                    if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                    else Modifier.border(1.dp, Color.LightGray, CircleShape)
                                )
                                .bouncyClickable { scope.launch { settings.setReaderBg(bg) } },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("A", color = palette.text, fontSize = 16.sp)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(bg.label(), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("重力感应旋转", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "不依赖系统的「自动旋转」开关，关掉后交回系统控制",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MetroSwitch(
                    checked = prefs.autoRotate,
                    onCheckedChange = { scope.launch { settings.setAutoRotate(it) } }
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("单手悬浮球", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "可拖动吸附屏幕边缘，点开把功能收拢到下半屏",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MetroSwitch(
                    checked = prefs.floatingBall,
                    onCheckedChange = { scope.launch { settings.setFloatingBall(it) } }
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("启动时自动打开上次阅读", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "关闭后启动进入书架",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MetroSwitch(
                    checked = prefs.autoOpenLast,
                    onCheckedChange = { scope.launch { settings.setAutoOpenLast(it) } }
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("阅读时保持屏幕常亮", style = MaterialTheme.typography.bodyMedium)
                }
                MetroSwitch(
                    checked = prefs.keepScreenOn,
                    onCheckedChange = { scope.launch { settings.setKeepScreenOn(it) } }
                )
            }

            // ================= RSS / AI 翻译 =================
            Spacer(Modifier.height(20.dp))
            Text("RSS · AI 翻译", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                "填自己的大模型 API（兼容 OpenAI /chat/completions）。翻译按段落缓存，重复内容不重复扣费。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))

            // ---------- 订阅自动刷新 ----------
            Text("订阅刷新", style = MaterialTheme.typography.titleSmall)
            Text(
                "选择订阅内容的更新方式",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf(
                    RssAutoRefresh.MODE_MANUAL to "仅手动",
                    RssAutoRefresh.MODE_ONOPEN to "打开时补刷",
                    RssAutoRefresh.MODE_SCHEDULED to "每天定时"
                ).forEach { (value, label) ->
                    PressFilterChip(
                        selected = prefs.rssRefreshMode == value,
                        onClick = { scope.launch { settings.setRssRefreshMode(value) } },
                        label = { Text(label) }
                    )
                    Spacer(Modifier.width(6.dp))
                }
            }
            Text(
                when (prefs.rssRefreshMode) {
                    RssAutoRefresh.MODE_ONOPEN -> "打开应用或进入 RSS 时，距上次刷新足够久就自动更新一次。"
                    RssAutoRefresh.MODE_SCHEDULED -> "到设定时间自动更新；错过的时间会在下次打开时补上。"
                    else -> "只在点右上角刷新按钮时更新。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (prefs.rssRefreshMode == RssAutoRefresh.MODE_ONOPEN) {
                Spacer(Modifier.height(8.dp))
                val hours = prefs.rssRefreshHours
                Text("补刷间隔：$hours 小时", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = hours.toFloat(),
                    onValueChange = { scope.launch { settings.setRssRefreshHours(it.toInt()) } },
                    valueRange = 1f..72f,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (prefs.rssRefreshMode == RssAutoRefresh.MODE_SCHEDULED) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = refreshTimes,
                    onValueChange = { refreshTimes = it },
                    label = { Text("刷新时间点") },
                    placeholder = { Text("08:00,20:00") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        PressTextButton(onClick = {
                            val normalized = RssAutoRefresh.formatTimes(RssAutoRefresh.parseTimes(refreshTimes))
                            refreshTimes = normalized.ifBlank { "08:00,20:00" }
                            scope.launch { settings.setRssRefreshTimes(refreshTimes) }
                        }) { Text("保存") }
                    }
                )
                val parsed = RssAutoRefresh.parseTimes(refreshTimes)
                Text(
                    if (parsed.isEmpty()) "请用 24 小时制，如 08:00,12:30,20:00（最多 8 个）"
                    else "已设 ${parsed.size} 个时间点：" + RssAutoRefresh.formatTimes(parsed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                RssAutoRefresh.describeLastAt(prefs.rssAutoLastAt, System.currentTimeMillis()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))

            // ---- 劝学提醒与勋章 ----
            Text("劝学提醒与勋章", style = MaterialTheme.typography.titleSmall)
            Text(
                "超过 12 小时没读书，白天送你一句诗",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("劝学提醒", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "只在 8:00–22:00 提醒，每天最多一条；看 RSS 不计入",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MetroSwitch(
                    checked = prefs.motivationEnabled,
                    onCheckedChange = { on ->
                        scope.launch { settings.setMotivationEnabled(on) }
                        MotivationManager.onEnabledChanged(on)
                        if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            !NotificationHelper.enabled(context)
                        ) {
                            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                )
            }
            Spacer(Modifier.height(4.dp))

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("启用翻译", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "关闭后文章页不会发起翻译请求",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                MetroSwitch(
                    checked = prefs.translateEnabled,
                    onCheckedChange = { scope.launch { settings.setTranslateEnabled(it) } }
                )
            }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = apiBase,
                onValueChange = {
                    apiBase = it
                    scope.launch { settings.setTranslateApiBase(it.trim()) }
                },
                label = { Text("API Base URL") },
                placeholder = { Text("https://api.openai.com/v1") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = apiKey,
                onValueChange = {
                    apiKey = it
                    scope.launch { settings.setTranslateApiKey(it.trim()) }
                },
                label = { Text("API Key") },
                placeholder = { Text("sk-...") },
                singleLine = true,
                visualTransformation = if (showKey) androidx.compose.ui.text.input.VisualTransformation.None
                else PasswordVisualTransformation(),
                trailingIcon = {
                    PressTextButton(onClick = { showKey = !showKey }) {
                        Text(if (showKey) "隐藏" else "显示")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row {
                OutlinedTextField(
                    value = model,
                    onValueChange = {
                        model = it
                        scope.launch { settings.setTranslateModel(it.trim()) }
                    },
                    label = { Text("模型") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    value = targetLang,
                    onValueChange = {
                        targetLang = it
                        scope.launch { settings.setTranslateTargetLang(it.trim()) }
                    },
                    label = { Text("目标语言") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(14.dp))
            Text("缓存上限  ${cacheLimit.toInt()} 条", style = MaterialTheme.typography.titleSmall)
            Slider(
                value = cacheLimit,
                onValueChange = { cacheLimit = it },
                valueRange = 50f..5000f,
                modifier = Modifier.fillMaxWidth(),
                onValueChangeFinished = { scope.launch { settings.setTranslateCacheLimit(cacheLimit.toInt()) } }
            )
            Text(
                "达到上限后自动删除最旧的缓存",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "当前缓存 ${if (cacheCount < 0) "…" else cacheCount} 条",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                PressTextButton(onClick = {
                    scope.launch {
                        app.rss.clearTranslateCache()
                        cacheCount = app.rss.translateCacheCount()
                    }
                }) { Text("清空缓存") }
            }

            // ================= 语音朗读 =================
            Spacer(Modifier.height(20.dp))
            Text("🔊 语音朗读 · 精选音色", style = MaterialTheme.typography.titleLarge)
            Text(
                "中文神经网络音色，按住试听。不同氛围由语速、音调、音量与句间留白组合实现；朗读按钮在阅读页与文章页顶部。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(10.dp))
            Text("男声", style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary)
            VoicePicker(
                voices = com.latiao.reader.data.tts.TtsVoices.MALE,
                selectedId = prefs.ttsVoiceId,
                onSelect = { scope.launch { settings.setTtsVoice(it) } }
            )
            Text("女声", style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
            VoicePicker(
                voices = com.latiao.reader.data.tts.TtsVoices.FEMALE,
                selectedId = prefs.ttsVoiceId,
                onSelect = { scope.launch { settings.setTtsVoice(it) } }
            )

            Spacer(Modifier.height(10.dp))
            Text("朗读氛围", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                com.latiao.reader.data.tts.TtsVoices.MOODS.values.forEach { m ->
                    PressFilterChip(
                        selected = prefs.ttsMood == m.key,
                        onClick = { scope.launch { settings.setTtsMood(m.key) } },
                        label = { Text(m.label, fontSize = 11.sp) }
                    )
                }
            }
            Text(
                com.latiao.reader.data.tts.TtsVoices.mood(prefs.ttsMood).desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(Modifier.height(10.dp))
            Text("音频缓存上限  ${prefs.ttsCacheLimit} 段", style = MaterialTheme.typography.titleSmall)
            Slider(
                value = prefs.ttsCacheLimit.toFloat(),
                onValueChange = { scope.launch { settings.setTtsCacheLimit(it.toInt()) } },
                valueRange = 50f..2000f,
                steps = 39
            )
            Text(
                "命中缓存的段落不会重复合成，达到上限后自动删除最旧缓存",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "当前音频缓存 ${if (ttsCacheCount < 0) "…" else ttsCacheCount} 段",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)
                )
                PressTextButton(onClick = {
                    scope.launch {
                        app.tts.clearCache()
                        ttsCacheCount = app.tts.cacheCount()
                    }
                }) { Text("清空缓存") }
            }

            Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun VoicePicker(
    voices: List<com.latiao.reader.data.tts.TtsVoices.Voice>,
    selectedId: String,
    onSelect: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        voices.forEach { v ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RectangleShape)
                    .background(if (selectedId == v.id) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant)
                    .bouncyClickable { onSelect(v.id) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("${v.name}  ·  ${v.persona}", style = MaterialTheme.typography.bodyMedium,
                        color = if (selectedId == v.id) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurface)
                    Text(v.hook, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

fun fontFamilyOf(font: ReaderFont): FontFamily = when (font) {
    ReaderFont.SANS -> FontFamily.Default
    ReaderFont.SERIF -> FontFamily.Serif
    ReaderFont.MONO -> FontFamily.Monospace
}
