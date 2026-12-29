package com.latiao.reader.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.floor
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Metro 设计语言（Windows Phone 那一套）：
 * - 纯色扁平色块，直角，无阴影、无描边、无拟物；
 * - 强调色作为唯一的高亮手段，选中态是「实底反白」而不是加边框；
 * - 大号 Light 字重标题 + 全大写、宽字距的小标签（Pivot 页眉）；
 * - 严格的网格与留白，元素之间用 2~4dp 的硬缝分隔。
 *
 * 阅读正文配色仍由 ReaderBg / paletteOf 控制，不在这里改：
 * 阅读区的护眼色、字号、行距是用户可配置项，Metro 只负责界面框架。
 */
object MetroPalette {
    // Windows Phone 8 标准 20 色强调色板（与桌面端 WP8_COLORS 逐项一致）
    val Cobalt = Color(0xFF0050EF)
    val Cyan = Color(0xFF1BA1E2)
    val Teal = Color(0xFF00ABA9)
    val Lime = Color(0xFFA4C400)
    val Green = Color(0xFF60A917)
    val Emerald = Color(0xFF008A00)
    val Orange = Color(0xFFFA6800)
    val Amber = Color(0xFFF0A30A)
    val Red = Color(0xFFE51400)
    val Crimson = Color(0xFFA20025)
    val Magenta = Color(0xFFD80073)
    val Pink = Color(0xFFF472D0)
    val Violet = Color(0xFFAA00FF)
    val Indigo = Color(0xFF6A00FF)
    val Steel = Color(0xFF647687)
    val Yellow = Color(0xFFE3C800)
    val Brown = Color(0xFF825A2C)
    val Olive = Color(0xFF6D8764)
    val Mauve = Color(0xFF76608A)
    val Sienna = Color(0xFFA0522D)
    val Taupe = Color(0xFF87794E)
    val defaultAccent = Cobalt
    val defaultHex = "#0050EF"

    val palette: List<Color> = listOf(
        Lime, Green, Emerald, Cyan, Cobalt, Indigo, Violet, Pink, Magenta, Crimson,
        Red, Orange, Amber, Yellow, Brown, Olive, Steel, Mauve, Sienna, Taupe
    )

    /** 解析 "#RRGGBB"；非法值回退到钴蓝 */
    fun parseHex(hex: String?, fallback: Color = defaultAccent): Color {
        if (hex.isNullOrBlank()) return fallback
        return try { Color(android.graphics.Color.parseColor(hex)) } catch (_: Exception) { fallback }
    }

    /** 分类磁贴色：统一到 WP8 标准色；自定义分类按名字散列取色，稳定且不撞色 */
    fun forCategory(name: String): Color = when (name.trim()) {
        "时尚" -> Magenta
        "科技" -> Cobalt
        "文艺" -> Indigo
        "体育" -> Lime
        "经济" -> Amber
        "政治" -> Red
        "军事" -> Steel
        "未分类" -> Cyan
        else -> {
            val h = name.hashCode().let { if (it < 0) -it else it }
            palette[h % palette.size]
        }
    }
}

data class MetroColors(
    val accent: Color,
    val onAccent: Color,
    val background: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val text: Color,
    val muted: Color,
    val divider: Color,
    val bar: Color,
    val onBar: Color,
    val isDark: Boolean
)

/** Windows Phone 8 浅色主题：纯白底 + 纯黑字，强调色由设置里的 20 色决定 */
fun metroLightColors(accent: Color = MetroPalette.defaultAccent) = MetroColors(
    accent = accent,
    onAccent = Color.White,
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFFFFFFF),
    surfaceAlt = Color(0xFFF2F2F2),
    text = Color(0xFF000000),
    muted = Color(0xFF666666),
    divider = Color(0xFFE0E0E0),
    bar = Color(0xFFFFFFFF),
    onBar = Color(0xFF000000),
    isDark = false
)

/** Windows Phone 8 深色主题：纯黑底 + 纯白字 */
fun metroDarkColors(accent: Color = MetroPalette.defaultAccent) = MetroColors(
    accent = accent,
    onAccent = Color.White,
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceAlt = Color(0xFF1A1A1A),
    text = Color(0xFFFFFFFF),
    muted = Color(0xFF9A9A9A),
    divider = Color(0xFF2B2B2B),
    bar = Color(0xFF000000),
    onBar = Color(0xFFFFFFFF),
    isDark = true
)

val LocalMetroColors = staticCompositionLocalOf { metroLightColors() }

/** 全局直角：Material3 的 Card / Button / TextField 默认圆角全部抹平 */
private val MetroSquare = RoundedCornerShape(0.dp)
val MetroShapes = Shapes(
    extraSmall = MetroSquare,
    small = MetroSquare,
    medium = MetroSquare,
    large = MetroSquare,
    extraLarge = MetroSquare
)

/** Segoe WP 的替代：系统无衬线 + Light 字重大标题 + 宽字距小标签 */
fun metroTypography() = Typography(
    // r2 字重阶梯：只有超大展示字用 Light；标题用 Semibold，小节/标签用 Bold，元信息 Medium
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Light, fontSize = 52.sp, letterSpacing = (-1).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 24.sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 20.sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 18.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 0.4.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, letterSpacing = 0.6.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 0.8.sp)
)

/** 供 Theme.kt 的 ReaderAppTheme 调用；返回 Metro 化的 Material3 配色 */
@Composable
fun MetroColorScheme(c: MetroColors) = if (c.isDark) {
    darkColorScheme(
        primary = c.accent,
        onPrimary = c.onAccent,
        primaryContainer = c.accent,
        onPrimaryContainer = c.onAccent,
        secondary = c.accent,
        onSecondary = c.onAccent,
        background = c.background,
        onBackground = c.text,
        surface = c.surface,
        onSurface = c.text,
        surfaceVariant = c.surfaceAlt,
        onSurfaceVariant = c.muted,
        outline = c.divider,
        outlineVariant = c.divider
    )
} else {
    lightColorScheme(
        primary = c.accent,
        onPrimary = c.onAccent,
        primaryContainer = c.accent,
        onPrimaryContainer = c.onAccent,
        secondary = c.accent,
        onSecondary = c.onAccent,
        background = c.background,
        onBackground = c.text,
        surface = c.surface,
        onSurface = c.text,
        surfaceVariant = c.surfaceAlt,
        onSurfaceVariant = c.muted,
        outline = c.divider,
        outlineVariant = c.divider
    )
}

/**
 * Metro Pivot 页眉：顶部小号全大写标签 + 大号 Light 标题，纯色、无阴影、底部一道硬线。
 * trailing 里放方形操作磁贴，不再放一排圆形图标按钮。
 */
@Composable
fun MetroPageHeader(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String = "阅书  READER",
    trailing: @Composable RowScope.() -> Unit = {}
) {
    val c = LocalMetroColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(c.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    eyebrow,
                    color = c.accent,
                    fontSize = 10.sp,
                    letterSpacing = 2.2.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    title,
                    color = c.text,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = (-0.5).sp
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
    }
}

/**
 * Windows 10 Mobile 风格 Pivot 页眉：当前页用 48sp Light 大字，下一页标题以灰字跟在右侧，
 * 点一下灰色的下一页即可切换（对应桌面的 Pivot 大字导航）。
 */
@Composable
fun MetroPivotHeader(
    title: String,
    modifier: Modifier = Modifier,
    nextTitle: String? = null,
    onNext: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    val c = LocalMetroColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(c.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                Text(
                    title,
                    color = c.text,
                    fontSize = 48.sp,
                    lineHeight = 52.sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = (-1).sp,
                    maxLines = 1
                )
                if (nextTitle != null) {
                    Spacer(Modifier.width(16.dp))
                    Text(
                        nextTitle,
                        color = c.muted.copy(alpha = 0.55f),
                        fontSize = 48.sp,
                        lineHeight = 52.sp,
                        fontWeight = FontWeight.Light,
                        letterSpacing = (-1).sp,
                        maxLines = 1,
                        modifier = Modifier
                            .bouncyClickable(enabled = onNext != null) { onNext?.invoke() }
                            .padding(bottom = 4.dp)
                    )
                }
            }
            Row(verticalAlignment = Alignment.Bottom, content = trailing)
        }
    }
}

/**
 * WP10 Pivot 标题条（移动端）：书架 / 订阅 / 设置 三个大字排成横向条，
 * 当前页标题停在最左，下一页灰字露在右侧；跟手横向平移，点标题可直接跳页。
 * currentPage / offsetFraction 直接来自 PagerState。
 */
@Composable
fun MetroPivotStrip(
    titles: List<String>,
    currentPage: Int,
    offsetFraction: Float,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalMetroColors.current
    val density = LocalDensity.current
    val widths = remember { mutableStateListOf<Int>().also { list -> titles.forEach { list.add(0) } } }
    if (widths.size != titles.size) {
        while (widths.size < titles.size) widths.add(0)
        while (widths.size > titles.size) widths.removeAt(widths.size - 1)
    }
    val gapPx = with(density) { 18.dp.roundToPx() }
    val leftPx = with(density) { 20.dp.roundToPx() }
    val topPx = with(density) { 12.dp.roundToPx() }
    val base = FloatArray(titles.size)
    base[0] = leftPx.toFloat()
    for (i in 1 until titles.size) base[i] = base[i - 1] - (widths[i - 1] + gapPx)
    val pos = (currentPage + offsetFraction).coerceIn(0f, (titles.size - 1).toFloat())
    val i0 = floor(pos).toInt().coerceIn(0, titles.size - 1)
    val i1 = (i0 + 1).coerceAtMost(titles.size - 1)
    val frac = pos - i0
    val x = (base[i0] + (base[i1] - base[i0]) * frac).toInt()

    Box(
        modifier
            .fillMaxWidth()
            .background(c.background)
            .statusBarsPadding()
            .height(92.dp)
            .clipToBounds()
    ) {
        Row(
            modifier = Modifier.offset { IntOffset(x, topPx) },
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.Top
        ) {
            titles.forEachIndexed { i, t ->
                Text(
                    t,
                    color = if (i == currentPage) c.text else c.muted.copy(alpha = 0.55f),
                    fontSize = 52.sp,
                    lineHeight = 56.sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = (-1).sp,
                    maxLines = 1,
                    modifier = Modifier
                        .onGloballyPositioned { if (widths[i] != it.size.width) widths[i] = it.size.width }
                        .bouncyClickable(scaleDown = 0.98f) { onSelect(i) }
                        .padding(bottom = 4.dp)
                )
            }
        }
    }
}

/** 方形图标按钮（Metro 磁贴的最小形态） */
@Composable
fun MetroSquareButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 42.dp
) {
    val c = LocalMetroColors.current
    Box(
        modifier = modifier
            .size(size)
            .background(
                when {
                    !enabled -> c.surfaceAlt.copy(alpha = 0.5f)
                    active -> c.accent
                    else -> c.surfaceAlt
                }
            )
            .bouncyClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (active && enabled) c.onAccent else c.text.copy(alpha = if (enabled) 1f else 0.4f),
            modifier = Modifier.size(20.dp)
        )
    }
}

/** 方形筛选 chip：选中 = 强调色实底反白（Metro 的 toggle 语义） */
@Composable
fun MetroChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = LocalMetroColors.current
    Box(
        modifier = modifier
            .background(if (selected) c.accent else c.surfaceAlt)
            .bouncyClickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (selected) c.onAccent else c.text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1
        )
    }
}
