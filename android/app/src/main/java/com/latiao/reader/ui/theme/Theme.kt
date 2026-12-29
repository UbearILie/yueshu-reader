package com.latiao.reader.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import com.latiao.reader.util.ReaderBg

/**
 * 全局主题：Metro 化配色 + 全直角形状 + 无涟漪 + r2 字重排版。
 * LocalMetroColors 让自定义组件能直接取到强调色 / 磁贴色，不必绕过 MaterialTheme。
 */
@Composable
fun ReaderAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accentHex: String = MetroPalette.defaultHex,
    content: @Composable () -> Unit
) {
    val accent = MetroPalette.parseHex(accentHex)
    val metro = if (darkTheme) metroDarkColors(accent) else metroLightColors(accent)
    CompositionLocalProvider(LocalMetroColors provides metro, LocalIndication provides MetroNoIndication) {
        MaterialTheme(
            colorScheme = MetroColorScheme(metro),
            typography = metroTypography(),
            shapes = MetroShapes,
            content = content
        )
    }
}

/** 阅读区配色 */
data class ReaderPalette(
    val background: Color,
    val text: Color,
    val muted: Color,
    val title: Color,
    val highlight: Color,
    val isDark: Boolean,
    /** 代码块 / 表格的底色，用半透明中性灰，深浅背景上都看得见 */
    val codeBg: Color = Color(0x1A808080),
    /** 行内代码与代码的文字色 */
    val codeText: Color = text
)

fun paletteOf(bg: ReaderBg): ReaderPalette = when (bg) {
    ReaderBg.WHITE -> ReaderPalette(
        background = Color(0xFFFFFFFF),
        text = Color(0xFF1F2126),
        muted = Color(0xFF8A8A96),
        title = Color(0xFF101114),
        highlight = Color(0xFFFFF3B0),
        isDark = false
    )
    ReaderBg.PAPER -> ReaderPalette(
        background = Color(0xFFF7F1E3),
        text = Color(0xFF3C3529),
        muted = Color(0xFF8C8270),
        title = Color(0xFF2A2519),
        highlight = Color(0xFFF6E58D),
        isDark = false
    )
    ReaderBg.GREEN -> ReaderPalette(
        background = Color(0xFFE8EFE3),
        text = Color(0xFF27302A),
        muted = Color(0xFF76867A),
        title = Color(0xFF1C241E),
        highlight = Color(0xFFD8E9B0),
        isDark = false
    )
    ReaderBg.GRAY -> ReaderPalette(
        background = Color(0xFFF1F1F4),
        text = Color(0xFF232329),
        muted = Color(0xFF87878F),
        title = Color(0xFF14141A),
        highlight = Color(0xFFE4E4F0),
        isDark = false
    )
    ReaderBg.DARK -> ReaderPalette(
        background = Color(0xFF1C1C20),
        text = Color(0xFFC7C7CE),
        muted = Color(0xFF7C7C88),
        title = Color(0xFFE4E4EA),
        highlight = Color(0xFF4A4634),
        isDark = true
    )
    ReaderBg.BLACK -> ReaderPalette(
        background = Color(0xFF000000),
        text = Color(0xFF9C9CA6),
        muted = Color(0xFF5C5C68),
        title = Color(0xFFC4C4CC),
        highlight = Color(0xFF33301F),
        isDark = true
    )
}

fun ReaderBg.isDarkBg(): Boolean = this == ReaderBg.DARK || this == ReaderBg.BLACK

fun ReaderBg.label(): String = when (this) {
    ReaderBg.WHITE -> "纯白"
    ReaderBg.PAPER -> "米黄"
    ReaderBg.GREEN -> "护眼绿"
    ReaderBg.GRAY -> "浅灰"
    ReaderBg.DARK -> "夜间灰"
    ReaderBg.BLACK -> "纯黑"
}
