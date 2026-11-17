package com.latiao.reader.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import android.graphics.Rect
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeGestures
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NavigateBefore
import androidx.compose.material.icons.filled.NavigateNext
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.ui.theme.label
import com.latiao.reader.ui.theme.paletteOf
import com.latiao.reader.util.ReaderBg
import com.latiao.reader.util.ReaderPrefs
import com.latiao.reader.util.ReaderSettings
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 球的视觉直径 */
private val BALL_SIZE = 54.dp

/** 可点击热区（比视觉球大一圈，手指更容易命中） */
private val HIT_SIZE = 70.dp

/** 位移小于此值判定为「点击」，大于则进入拖动 */
private val TAP_SLOP = 10.dp

/** 球与屏幕边缘（系统栏 / 系统返回手势区 / 国产 ROM 的边缘防误触区）的最小间距 */
private val MIN_EDGE_GAP = 24.dp

/**
 * 可拖动并自动吸边的悬浮球，点击后把全部功能收拢到屏幕下半部分的左下 / 右下角，
 * 具体靠哪边取决于球停在屏幕左半还是右半。
 *
 * 手势说明：自行处理 down → move → up 全流程，而不是用 detectDragGestures
 * （后者要位移超过 touchSlop 才回调，会导致「手指很稳的点击」完全收不到事件）。
 */
@Composable
fun FloatingBallMenu(
    prefs: ReaderPrefs,
    settings: ReaderSettings,
    chapterTitle: String,
    ratio: Float,
    onRatioChange: (Float) -> Unit,
    isPdf: Boolean,
    chapterCount: Int,
    onOpenToc: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onAddBookmark: () -> Unit,
    onAddNote: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenShelf: () -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val scope = rememberCoroutineScope()

        val ballPx = with(density) { BALL_SIZE.toPx() }
        val hitPx = with(density) { HIT_SIZE.toPx() }
        val hitPad = (hitPx - ballPx) / 2f
        val tapSlopPx = with(density) { TAP_SLOP.toPx() }
        val minGap = with(density) { MIN_EDGE_GAP.toPx() }

        // Android 15/16 起强制 edge-to-edge：左右边缘是系统返回手势热区，
        // 贴边的触摸会被系统拦走（表现为「点不动」），所以必须把这些区域全部排除掉。
        val insetLeft = maxOf(
            WindowInsets.systemGestures.getLeft(density, LayoutDirection.Ltr).toFloat(),
            WindowInsets.navigationBars.getLeft(density, LayoutDirection.Ltr).toFloat(),
            minGap
        )
        val insetRight = maxOf(
            WindowInsets.systemGestures.getRight(density, LayoutDirection.Ltr).toFloat(),
            WindowInsets.navigationBars.getRight(density, LayoutDirection.Ltr).toFloat(),
            minGap
        )
        val insetTop = maxOf(
            WindowInsets.statusBars.getTop(density).toFloat(),
            minGap
        )
        val insetBottom = maxOf(
            WindowInsets.systemGestures.getBottom(density).toFloat(),
            WindowInsets.navigationBars.getBottom(density).toFloat(),
            minGap
        )

        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }

        val minX = insetLeft
        val maxX = (maxW - ballPx - insetRight).coerceAtLeast(minX)
        val minY = insetTop
        val maxY = (maxH - ballPx - insetBottom).coerceAtLeast(minY)

        // 面板底部要避开 home 手势条
        val panelBottomInset = with(density) {
            maxOf(
                WindowInsets.safeGestures.getBottom(density),
                WindowInsets.navigationBars.getBottom(density)
            ).toFloat().toDp()
        }

        var expanded by remember { mutableStateOf(false) }
        // 供「拖动处理器」与「官方 clickable」共享：true 表示本次触摸是拖动，不要当成点击
        var dragging by remember { mutableStateOf(false) }

        val animX = remember { Animatable(prefs.ballX.coerceIn(0f, 1f) * (maxX - minX) + minX) }
        val animY = remember { Animatable(prefs.ballY.coerceIn(0f, 1f) * (maxY - minY) + minY) }

        // 横竖屏切换 / 窗口尺寸变化后按保存的比例重新定位
        LaunchedEffect(maxW, maxH) {
            animX.snapTo(prefs.ballX.coerceIn(0f, 1f) * (maxX - minX) + minX)
            animY.snapTo(prefs.ballY.coerceIn(0f, 1f) * (maxY - minY) + minY)
        }

        fun persistPosition() {
            val fx = ((animX.value - minX) / (maxX - minX).coerceAtLeast(1f)).coerceIn(0f, 1f)
            val fy = ((animY.value - minY) / (maxY - minY).coerceAtLeast(1f)).coerceIn(0f, 1f)
            scope.launch { settings.setBallPosition(fx, fy) }
        }

        fun resetPosition() {
            scope.launch {
                val tx = (maxX - minX) + minX
                val ty = 0.62f * (maxY - minY) + minY
                animX.animateTo(tx, tween(220))
                animY.animateTo(ty, tween(220))
                persistPosition()
            }
        }

        // 球心在屏幕左半边 → 面板贴左下；否则贴右下
        val sideLeft = animX.value + ballPx / 2f < maxW / 2f

        if (expanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x33000000))
                    .clickable { expanded = false }
            )
        }

        AnimatedVisibility(
            visible = expanded,
            modifier = Modifier.align(if (sideLeft) Alignment.BottomStart else Alignment.BottomEnd),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            BallPanel(
                prefs = prefs,
                settings = settings,
                chapterTitle = chapterTitle,
                ratio = ratio,
                bottomInset = panelBottomInset,
                onRatioChange = onRatioChange,
                isPdf = isPdf,
                chapterCount = chapterCount,
                onOpenToc = { expanded = false; onOpenToc() },
                onPrevChapter = onPrevChapter,
                onNextChapter = onNextChapter,
                onAddBookmark = { expanded = false; onAddBookmark() },
                onAddNote = { expanded = false; onAddNote() },
                onOpenBookmarks = { expanded = false; onOpenBookmarks() },
                onOpenNotes = { expanded = false; onOpenNotes() },
                onOpenShelf = { expanded = false; onOpenShelf() },
                onOpenSettings = { expanded = false; onOpenSettings() },
                onResetBall = ::resetPosition,
                onBack = { expanded = false; onBack() },
                onClose = { expanded = false }
            )
        }

        val view = LocalView.current
        // 把悬浮球所在矩形声明为「系统手势排除区」：
        // 这样即使球贴着屏幕边缘，系统的侧边返回手势也不会抢走这一块的触摸。
        DisposableEffect(view) {
            onDispose {
                if (Build.VERSION.SDK_INT >= 29) view.systemGestureExclusionRects = emptyList()
            }
        }

        // 悬浮球本体：展开面板后整颗球隐去（避免挡住面板），点面板外的任意位置即可收起
        AnimatedVisibility(
            visible = !expanded,
            modifier = Modifier.offset {
                IntOffset(
                    (animX.value - hitPad).roundToInt(),
                    (animY.value - hitPad).roundToInt()
                )
            },
            enter = scaleIn() + fadeIn(),
            exit = scaleOut() + fadeOut()
        ) {
            // 外层是放大的热区，内层才是可见的圆球
            Box(
                modifier = Modifier
                    .size(HIT_SIZE)
                    .onGloballyPositioned { coords ->
                    if (Build.VERSION.SDK_INT >= 29) {
                        val p = coords.localToWindow(Offset.Zero)
                        val w = coords.size.width
                        val h = coords.size.height
                        view.systemGestureExclusionRects = listOf(
                            Rect(
                                p.x.toInt() - 8,
                                p.y.toInt() - 8,
                                (p.x + w).toInt() + 8,
                                (p.y + h).toInt() + 8
                            )
                        )
                    }
                }
                // 只负责「拖动」：点击交给下面官方的 clickable，两条通路互不干扰
                .pointerInput(minX, maxX, minY, maxY, ballPx, maxW, maxH) {
                    awaitEachGesture {
                        // requireUnconsumed=false：即使 clickable 已经消费过这次按下，也要拿到它
                        // 注意：这里不 consume down，否则 clickable 收不到 down，点击会失效
                        val down = awaitFirstDown(requireUnconsumed = false)
                        dragging = false

                        var last = down.position
                        var total = 0f
                        var moved = false

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val pos = change.position
                            val dx = pos.x - last.x
                            val dy = pos.y - last.y
                            last = pos
                            total += kotlin.math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()

                            when {
                                !moved && total >= tapSlopPx -> {
                                    moved = true
                                    dragging = true
                                    // 把「判定为拖动之前」的那段位移一次性补上，避免球突然跳一下
                                    val jx = pos.x - down.position.x
                                    val jy = pos.y - down.position.y
                                    change.consume()
                                    scope.launch {
                                        animX.snapTo((animX.value + jx).coerceIn(minX, maxX))
                                        animY.snapTo((animY.value + jy).coerceIn(minY, maxY))
                                    }
                                }
                                moved -> {
                                    change.consume()
                                    scope.launch {
                                        animX.snapTo((animX.value + dx).coerceIn(minX, maxX))
                                        animY.snapTo((animY.value + dy).coerceIn(minY, maxY))
                                    }
                                }
                            }

                            if (!change.pressed) break
                        }

                        // 拖动结束 → 吸附到最近的一条边（点击不在这里处理）
                        if (moved) {
                            val cx = animX.value + ballPx / 2f
                            val cy = animY.value + ballPx / 2f
                            val dLeft = cx - minX
                            val dRight = (maxX + ballPx) - cx
                            val dTop = cy - minY
                            val dBottom = (maxY + ballPx) - cy
                            val nearest = min(min(dLeft, dRight), min(dTop, dBottom))
                            val targetX = when (nearest) {
                                dLeft -> minX
                                dRight -> maxX
                                else -> animX.value.coerceIn(minX, maxX)
                            }
                            val targetY = when (nearest) {
                                dTop -> minY
                                dBottom -> maxY
                                else -> animY.value.coerceIn(minY, maxY)
                            }
                            scope.launch {
                                animX.animateTo(targetX, tween(220))
                                animY.animateTo(targetY, tween(220))
                                persistPosition()
                            }
                        }
                    }
                }
                // 点击走 Compose 官方 tap 检测（最成熟可靠的一条通路）；
                // dragging 为 true 说明这是一次拖动的收尾，不重复触发展开/收起。
                // 再挂一条长按兜底：万一某些 ROM 把短按吃掉了，长按仍然能唤出面板。
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onLongClick = { expanded = true },
                    onClick = { if (!dragging) expanded = !expanded }
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(BALL_SIZE)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.95f))
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Menu,
                    contentDescription = "打开菜单",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        }
    }
}

@Composable
private fun BallPanel(
    prefs: ReaderPrefs,
    settings: ReaderSettings,
    chapterTitle: String,
    ratio: Float,
    bottomInset: Dp,
    onRatioChange: (Float) -> Unit,
    isPdf: Boolean,
    chapterCount: Int,
    onOpenToc: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onAddBookmark: () -> Unit,
    onAddNote: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenShelf: () -> Unit,
    onOpenSettings: () -> Unit,
    onResetBall: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var sliderValue by remember(ratio) { mutableStateOf(ratio.coerceIn(0f, 1f)) }

    Surface(
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .widthIn(max = 330.dp)
            .fillMaxHeight(0.62f)
            .padding(bottom = bottomInset + 8.dp)
            .padding(horizontal = 8.dp),
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 8.dp,
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(12.dp)
        ) {
            // 标题行
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        chapterTitle.ifBlank { "当前位置" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "已读 ${(sliderValue * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                BallIconButton(Icons.Default.Close, "关闭") { onClose() }
            }

            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                onValueChangeFinished = { onRatioChange(sliderValue) },
                modifier = Modifier.fillMaxWidth()
            )

            // 第一行：导航
            Row(modifier = Modifier.fillMaxWidth()) {
                BallTextButton(Icons.Default.List, "目录", Modifier.weight(1f)) { onOpenToc() }
                if (!isPdf && chapterCount > 1) {
                    BallTextButton(Icons.Default.NavigateBefore, "上一章", Modifier.weight(1f)) { onPrevChapter() }
                    BallTextButton(Icons.Default.NavigateNext, "下一章", Modifier.weight(1f)) { onNextChapter() }
                }
                BallTextButton(Icons.Default.ArrowBack, "返回", Modifier.weight(1f)) { onBack() }
            }

            // 第二行：书签 / 笔记
            Row(modifier = Modifier.fillMaxWidth()) {
                BallTextButton(Icons.Default.BookmarkAdd, "加书签", Modifier.weight(1f)) { onAddBookmark() }
                BallTextButton(Icons.Default.EditNote, "写笔记", Modifier.weight(1f)) { onAddNote() }
                BallTextButton(Icons.Default.Bookmarks, "书签列表", Modifier.weight(1f)) { onOpenBookmarks() }
                BallTextButton(Icons.Default.Notes, "笔记列表", Modifier.weight(1f)) { onOpenNotes() }
            }

            // 第三行：书架 / 设置
            Row(modifier = Modifier.fillMaxWidth()) {
                BallTextButton(Icons.AutoMirrored.Filled.LibraryBooks, "书架", Modifier.weight(1f)) { onOpenShelf() }
                BallTextButton(Icons.Default.Settings, "设置", Modifier.weight(1f)) { onOpenSettings() }
            }

            Spacer(Modifier.height(6.dp))

            // 字号快速调节
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("字号", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.weight(1f))
                BallStepButton("A-") {
                    scope.launch { settings.setFontSize((prefs.fontSize - 1).coerceAtLeast(14f)) }
                }
                Text(
                    "${prefs.fontSize.toInt()}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                BallStepButton("A+") {
                    scope.launch { settings.setFontSize((prefs.fontSize + 1).coerceAtMost(32f)) }
                }
            }

            Spacer(Modifier.height(8.dp))

            // 背景 / 主题快捷切换
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ReaderBg.entries.forEach { bg ->
                    val palette = paletteOf(bg)
                    val selected = prefs.readerBg == bg
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(palette.background)
                            .then(
                                if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                else Modifier.border(1.dp, Color.LightGray, CircleShape)
                            )
                            .clickable { scope.launch { settings.setReaderBg(bg) } },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("A", color = palette.text, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    prefs.readerBg.label(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(8.dp))

            // 旋转开关
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("重力感应旋转", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "不受系统自动旋转开关限制",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = prefs.autoRotate,
                    onCheckedChange = { scope.launch { settings.setAutoRotate(it) } }
                )
            }

            Spacer(Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("显示悬浮球", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(
                    checked = prefs.floatingBall,
                    onCheckedChange = { scope.launch { settings.setFloatingBall(it) } }
                )
            }

            // 悬浮球复位：球被拖到奇怪位置、或被系统手势区挡住时用它救回来
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onResetBall)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.MyLocation,
                    contentDescription = "复位悬浮球",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "复位悬浮球到右下角",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun BallTextButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun BallIconButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun BallStepButton(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}
