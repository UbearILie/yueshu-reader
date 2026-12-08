package com.latiao.reader.ui.badges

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroPageHeader
import com.latiao.reader.ui.theme.MetroSquareButton
import com.latiao.reader.ui.theme.bouncyClickable
import com.latiao.reader.util.MotivationManager
import com.latiao.reader.util.MotivationRules

/**
 * 勋章墙（Metro 风格：直角纯色块、2dp 硬缝、强调色实底反白）。
 * 三条赛道 × 5 级，未解锁灰显并显示达成条件；底部标语坦荡说明「勋章能干啥我们也不知道」。
 */
@Composable
fun BadgeScreen(onBack: () -> Unit) {
    val c = LocalMetroColors.current
    val stats = MotivationManager.stats()
    val seen = stats.seenBadges
    val got = MotivationManager.badges().count { it.id in seen }

    Scaffold(contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0)) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(c.background)
                .verticalScroll(rememberScrollState())
        ) {
            MetroPageHeader(
                title = "我的勋章",
                trailing = {
                    MetroSquareButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        onClick = onBack
                    )
                }
            )
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text(
                    "已解锁 $got / ${MotivationRules.BADGES.size}",
                    color = c.accent, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "累计阅读 ${stats.totalReadMs / 3_600_000} 小时 · 读完 ${stats.finishedBooks} 本 / ${stats.finishedPages} 页",
                    color = c.text, fontSize = 12.sp
                )
                Spacer(Modifier.height(14.dp))

                listOf("time" to "阅读时长", "books" to "读完本数", "pages" to "读完页数").forEach { (track, label) ->
                    Text(label, color = c.text, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MotivationRules.BADGES.filter { it.track == track }.forEach { b ->
                            val unlocked = b.id in seen
                            Box(
                                Modifier
                                    .weight(1f)
                                    .background(if (unlocked) c.accent else c.surface)
                                    .border(1.dp, c.divider)
                                    .padding(vertical = 12.dp, horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        if (unlocked) "★" else "☆",
                                        color = if (unlocked) c.onAccent else c.muted,
                                        fontSize = 20.sp
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        b.name,
                                        color = if (unlocked) c.onAccent else c.text,
                                        fontSize = 11.sp,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        b.desc,
                                        color = if (unlocked) c.onAccent else c.muted,
                                        fontSize = 9.sp,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
                Text(
                    "我们也不知道勋章能用来干啥……先收着吧。",
                    color = c.muted, fontSize = 11.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp)
                )
            }
        }
    }
}
