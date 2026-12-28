package com.latiao.reader.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.latiao.reader.ui.theme.bouncyCombinedClickable
import kotlinx.coroutines.delay

/**
 * WP10 动态磁贴（Flip / Cycle）的通用外壳：
 * - 每 [intervalMs] 毫秒自动翻到下一面；[enabled] 为 false（设置里关闭动态磁贴）时停在第一面；
 * - 翻面用 3D rotationX：先绕 X 轴抬起 90°，换面后从 -90° 落回 0°，对应 Windows Phone 的 Flip；
 * - [onClick] / [onLongClick] 收到当前显示的面索引/元素，方便“轮播头条”打开当下那一条。
 */
@Composable
fun FlipTile(
    pages: Int,
    modifier: Modifier = Modifier,
    key: Any? = null,
    enabled: Boolean = true,
    intervalMs: Long = 8000L,
    startDelayMs: Long = 2500L,
    onClick: ((Int) -> Unit)? = null,
    onLongClick: ((Int) -> Unit)? = null,
    content: @Composable (Int) -> Unit
) {
    val safePages = pages.coerceAtLeast(1)
    var page by remember(key) { mutableIntStateOf(0) }
    var shown by remember(key) { mutableIntStateOf(0) }
    val rotation = remember(key) { Animatable(0f) }
    val density = LocalDensity.current

    LaunchedEffect(key, safePages, enabled) {
        page = 0
        shown = 0
        rotation.snapTo(0f)
        if (!enabled || safePages <= 1) return@LaunchedEffect
        delay(startDelayMs)
        while (true) {
            page = (page + 1) % safePages
            delay(intervalMs)
        }
    }

    LaunchedEffect(page, enabled) {
        if (page == shown) return@LaunchedEffect
        if (!enabled) {
            shown = page
            rotation.snapTo(0f)
            return@LaunchedEffect
        }
        rotation.animateTo(90f, tween(170))
        shown = page
        rotation.snapTo(-90f)
        rotation.animateTo(0f, tween(230))
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                rotationX = rotation.value
                cameraDistance = 14f * density.density
            }
            .then(
                if (onClick != null || onLongClick != null) {
                    Modifier.bouncyCombinedClickable(
                        onClick = { onClick?.invoke(shown) },
                        onLongClick = onLongClick?.let { { it(shown) } }
                    )
                } else Modifier
            )
    ) {
        content(shown)
    }
}

/** 磁贴底部的深色渐变，保证白色标题在任意封面上都读得清（对应 WP10 磁贴的深色遮罩） */
fun tileScrim(): Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0.00f to Color.Transparent,
        0.42f to Color(0x66000000),
        1.00f to Color(0xE6000000)
    )
)

/** 选中磁贴的硬边描边（WP 风格：直角、无圆角） */
fun Modifier.tileOutline(selected: Boolean, color: Color): Modifier =
    if (selected) this.border(3.dp, color) else this
