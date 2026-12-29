package com.latiao.reader.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.latiao.reader.model.BookType
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.bouncyClickable
import kotlinx.coroutines.delay

/** WP8 标准格式色（无真实封面时的纯色文字磁贴底色；与桌面端一致） */
fun formatColor(type: BookType?): Color = when (type) {
    BookType.EPUB -> Color(0xFF0050EF)
    BookType.PDF -> Color(0xFFA0522D)
    BookType.TXT -> Color(0xFF008A00)
    BookType.MD, null -> Color(0xFF6A00FF)
}

data class MetroCmd(val icon: ImageVector, val label: String, val onClick: () -> Unit)

@Composable
private fun MetroCommandSquare(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = LocalMetroColors.current
    Column(
        modifier = Modifier
            .size(width = 40.dp, height = 42.dp)
            .background(c.surfaceAlt)
            .bouncyClickable(scaleDown = 0.96f, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = label, tint = c.text.copy(alpha = 0.86f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, color = c.text.copy(alpha = 0.8f), fontSize = 9.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * Pivot 页眉下方的页面命令行（取代底部导航条）：
 * 左侧摘要文字，右侧 2 个方形命令 + ⋯；⋯ 打开贴着按钮的扁平无投影菜单。
 */
@Composable
fun MetroPageBar(
    meta: String,
    primary: List<MetroCmd>,
    more: List<MetroCmd>,
    modifier: Modifier = Modifier
) {
    val c = LocalMetroColors.current
    var moreOpen by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 4.dp, bottom = 4.dp).height(42.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            meta,
            color = c.muted,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        primary.forEach { cmd ->
            MetroCommandSquare(cmd.icon, cmd.label, cmd.onClick)
            Spacer(Modifier.width(4.dp))
        }
        Box {
            MetroCommandSquare(Icons.Default.MoreHoriz, "更多", onClick = { moreOpen = !moreOpen })
            if (moreOpen) {
                Popup(
                    alignment = Alignment.TopEnd,
                    offset = IntOffset(0, 48),
                    onDismissRequest = { moreOpen = false },
                    properties = PopupProperties(focusable = true)
                ) {
                    Column(
                        Modifier
                            .width(208.dp)
                            .background(Color(0xFF1B1B1B))
                            .border(1.dp, Color(0xFF3A3A3A))
                            .padding(vertical = 4.dp)
                    ) {
                        more.forEach { item ->
                            MetroMenuRow(item.icon, item.label, danger = false) {
                                moreOpen = false
                                item.onClick()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MetroMenuRow(icon: ImageVector?, label: String, danger: Boolean = false, onClick: () -> Unit) {
    val tint = if (danger) Color(0xFFFF6B6B) else Color(0xFFFFFFFF)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .bouncyClickable(scaleDown = 0.98f, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint.copy(alpha = 0.9f), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
        }
        Text(label, color = tint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** 通用锚定扁平菜单（长按磁贴 / 管理行用），调用方把它放在 Popup 内 */
@Composable
fun MetroMenuPanel(items: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    Column(
        modifier
            .width(208.dp)
            .background(Color(0xFF1B1B1B))
            .border(1.dp, Color(0xFF3A3A3A))
            .padding(vertical = 4.dp)
    ) {
        items.forEach { (label, action) ->
            val danger = label.startsWith("删除") || label.startsWith("移出")
            MetroMenuRow(null, label, danger) { action() }
        }
    }
}

/** WP 风格状态条：平色、方角、无投影、自动消失（替代 Material Snackbar） */
@Composable
fun MetroStatusMessage(text: String?, onConsume: () -> Unit, modifier: Modifier = Modifier) {
    if (text == null) return
    val c = LocalMetroColors.current
    LaunchedEffect(text) {
        delay(2400)
        onConsume()
    }
    Box(
        modifier
            .fillMaxWidth()
            .background(if (c.isDark) Color(0xFF1B1B1B) else Color(0xFF111111))
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text(text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** 方角 WP ContentDialog：仅用于需要打断的确认 */
@Composable
fun MetroConfirmDialog(
    title: String,
    text: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = false
) {
    val c = LocalMetroColors.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color(0x8C000000)), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .background(if (c.isDark) Color(0xFF1B1B1B) else Color(0xFFFFFFFF))
                    .padding(22.dp)
            ) {
                Text(title, color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Text(text, color = c.muted, fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(22.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(44.dp)
                            .background(if (c.isDark) Color(0xFF2C2C2C) else Color(0xFFE8E8E8))
                            .bouncyClickable(scaleDown = 0.98f, onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) { Text("取消", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                    Box(
                        Modifier
                            .weight(1f)
                            .height(44.dp)
                            .background(if (danger) Color(0xFFC42B1C) else c.accent)
                            .bouncyClickable(scaleDown = 0.98f, onClick = onConfirm),
                        contentAlignment = Alignment.Center
                    ) { Text(confirmText, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

/** 方形复选框（WP 复选：方框 + 强调色实底白勾，无圆角、无水波） */
@Composable
fun MetroSquareCheckbox(checked: Boolean, modifier: Modifier = Modifier) {
    val c = LocalMetroColors.current
    Box(
        modifier
            .size(22.dp)
            .background(if (checked) c.accent else Color.Transparent)
            .border(2.dp, if (checked) c.accent else c.muted),
        contentAlignment = Alignment.Center
    ) {
        if (checked) Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

/** WP8 方形开关：直角描边轨道 + 方形滑块，无胶囊圆角、无弹簧过冲、无水波 */
@Composable
fun MetroSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier) {
    val c = LocalMetroColors.current
    val thumbX by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (checked) 24.dp else 2.dp,
        animationSpec = androidx.compose.animation.core.tween(120),
        label = "metroSwitch"
    )
    Box(
        modifier
            .size(width = 50.dp, height = 26.dp)
            .background(if (checked) c.accent.copy(alpha = 0.18f) else Color.Transparent)
            .border(2.dp, if (checked) c.accent else c.muted)
            .then(
                if (onCheckedChange != null) Modifier.bouncyClickable(scaleDown = 0.97f) { onCheckedChange(!checked) }
                else Modifier
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier
                .offset(x = thumbX)
                .size(20.dp)
                .background(if (checked) c.accent else c.muted)
        )
    }
}
