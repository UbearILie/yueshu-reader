package com.latiao.reader.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import kotlin.math.sqrt

/**
 * 全局无涟漪 Indication：Metro 的按压反馈是磁贴/按钮自身的压暗与轻微缩小，
 * 不是 Material 的水波扩散。由 ReaderAppTheme 通过 LocalIndication 提供。
 * 用 Compose 1.7 的 IndicationNodeFactory API（旧 IndicationInstance 已废弃）。
 */
object MetroNoIndication : IndicationNodeFactory {
    private class NoOpNode : Modifier.Node()

    override fun create(interactionSource: InteractionSource): DelegatableNode = NoOpNode()

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = System.identityHashCode(this)
}

/**
 * 全 App 统一的「按压体积变化」：按下时按 spring 缩小，松开带一点回弹地弹回原尺寸。
 *
 * 为什么要自己做一层：Material3 的默认反馈只有 ripple（一层水波），组件本身的体积不变，
 * 手指按下去时缺少「我确实按到了」的确认感。这里用 graphicsLayer 缩放，不改布局尺寸，
 * 所以不会挤动相邻磁贴，也不会触发列表重新测量。
 *
 * 实现刻意不依赖外部 interactionSource：这样可以直接挂到 Material3 的 Button /
 * IconButton / Card / FilterChip 上，不必改动它们内部的回调签名。事件只观察不消费，
 * 与 clickable、长按、列表滚动、悬浮球拖动可以共存。
 */
@Composable
fun Modifier.pressBounce(
    enabled: Boolean = true,
    scaleDown: Float = 0.97f
): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) scaleDown else 1f,
        animationSpec = tween(durationMillis = if (enabled && pressed) 90 else 160, easing = FastOutSlowInEasing),
        label = "pressBounce"
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            val slop = viewConfiguration.touchSlop
            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startX = down.position.x
                    val startY = down.position.y
                    var moved = false
                    pressed = true
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        // 明显位移说明用户在滚动列表或拖动画面，此时不再维持「按下」姿态
                        if (!moved && change != null) {
                            val dx = change.position.x - startX
                            val dy = change.position.y - startY
                            if (sqrt(dx * dx + dy * dy) > slop) {
                                moved = true
                                pressed = false
                            }
                        }
                        if (event.changes.none { it.pressed }) break
                    }
                    pressed = false
                }
            } finally {
                pressed = false
            }
        }
}

/** 带弹性体积反馈的 clickable，替代所有 Modifier.clickable。 */
@Composable
fun Modifier.bouncyClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    scaleDown: Float = 0.97f,
    onClick: () -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    return this
        .pressBounce(enabled, scaleDown)
        .clickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role,
            onClick = onClick
        )
}

/** 带弹性体积反馈的 combinedClickable（书架卡片的长按删除等）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.bouncyCombinedClickable(
    enabled: Boolean = true,
    scaleDown: Float = 0.97f,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    return this
        .pressBounce(enabled, scaleDown)
        .combinedClickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            onLongClick = onLongClick,
            onClick = onClick
        )
}

/** IconButton 包装：保持原有调用参数，只多一层按压体积变化。 */
@Composable
fun PressIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.pressBounce(enabled),
        enabled = enabled,
        content = content
    )
}

@Composable
fun PressButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.pressBounce(enabled),
        enabled = enabled,
        content = content
    )
}

@Composable
fun PressTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.pressBounce(enabled),
        enabled = enabled,
        content = content
    )
}

@Composable
fun PressOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.pressBounce(enabled),
        enabled = enabled,
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PressFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier.pressBounce(enabled),
        enabled = enabled,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PressCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.pressBounce(enabled),
        enabled = enabled,
        content = content
    )
}
