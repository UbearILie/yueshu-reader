package com.latiao.reader.ui.common
import com.latiao.reader.ui.theme.PressIconButton
import com.latiao.reader.ui.theme.PressTextButton
import com.latiao.reader.ui.theme.PressFilterChip

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.latiao.reader.data.tts.TtsPlayer
import com.latiao.reader.data.tts.TtsVoices

/**
 * 悬浮朗读控制条。
 * 提供 播放/暂停/停止/上一段/下一段 + 音色选择 + 氛围选择。
 * 「收起」只隐藏面板并保留播放进度，重开时继续朗读；「停止」才真正结束。
 */
@Composable
fun TtsBar(
    player: TtsPlayer,
    onDismiss: () -> Unit,
    voiceId: String,
    moodKey: String,
    onVoiceChange: (String) -> Unit,
    onMoodChange: (String) -> Unit
) {
    val state by player.state.collectAsState()
    var showPicker by remember { mutableStateOf(false) }

    // 暂停 / 准备中 / 出错时都要留着面板，只有真正停止或朗读结束才消失
    val hasSession = state.speaking || state.paused || state.loading ||
        state.error.isNotBlank() || showPicker
    if (!hasSession || state.hidden) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            // 标题 / 音色
            Column(modifier = Modifier.weight(1f)) {
                val voice = TtsVoices.byId(voiceId)
                Text("🔊 ${voice.name} · ${TtsVoices.mood(moodKey).label}",
                    fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (state.loading) "准备中…"
                    else if (state.error.isNotBlank()) state.error
                    else if (state.paused) "已暂停"
                    else "第 ${state.index + 1} / ${state.total} 段",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }

            PressIconButton(onClick = { player.skipPrev() }, enabled = state.total > 1) {
                Icon(Icons.Default.SkipPrevious, contentDescription = "上一段", modifier = Modifier.size(20.dp))
            }
            PressIconButton(onClick = {
                if (state.paused) player.resume() else player.pause()
            }) {
                Icon(
                    if (state.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                    contentDescription = if (state.paused) "继续" else "暂停",
                    modifier = Modifier.size(26.dp)
                )
            }
            PressIconButton(onClick = { player.skipNext() }, enabled = state.total > 1) {
                Icon(Icons.Default.SkipNext, contentDescription = "下一段", modifier = Modifier.size(20.dp))
            }
            // 收起面板：保留进度，重开继续
            PressIconButton(onClick = {
                player.hide()
                onDismiss()
            }) {
                Icon(Icons.Default.Close, contentDescription = "收起面板（继续朗读）", modifier = Modifier.size(20.dp))
            }
            // 真正停止
            PressIconButton(onClick = {
                player.stop()
                onDismiss()
            }) {
                Icon(Icons.Default.Stop, contentDescription = "停止朗读", modifier = Modifier.size(20.dp))
            }
        }

        // 音色 / 氛围 快速切换
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("音色与氛围", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f)) {}
            PressTextButton(onClick = { showPicker = !showPicker }) {
                Text(if (showPicker) "收起" else "切换", fontSize = 12.sp)
            }
        }

        if (showPicker) {
            Text("男声", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
            VoiceChips(TtsVoices.MALE, voiceId, onVoiceChange)
            Text("女声", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
            VoiceChips(TtsVoices.FEMALE, voiceId, onVoiceChange)
            Text("氛围", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
            LazyRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TtsVoices.MOODS.values.forEach { m ->
                    item(key = m.key) {
                        PressFilterChip(
                            selected = moodKey == m.key,
                            onClick = { onMoodChange(m.key) },
                            label = { Text(m.label, fontSize = 11.sp) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceChips(
    voices: List<TtsVoices.Voice>,
    voiceId: String,
    onVoiceChange: (String) -> Unit
) {
    LazyRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        voices.forEach { v ->
            item(key = v.id) {
                PressFilterChip(
                    selected = voiceId == v.id,
                    onClick = { onVoiceChange(v.id) },
                    label = { Text(v.name, fontSize = 11.sp) }
                )
            }
        }
    }
}
