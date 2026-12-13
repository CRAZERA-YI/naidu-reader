package com.lingoreader.app.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lingoreader.app.tts.AudiobookSleepMode
import com.lingoreader.app.tts.AudiobookUiState
import com.lingoreader.app.tts.VoiceProfile

/**
 * Fanqie-Novel-Style compact floating mini player bar shown at bottom while reading along with highlighted sentences.
 */
@Composable
fun FanqieMiniAudiobookBar(
    state: AudiobookUiState,
    activeVoice: VoiceProfile,
    onExpand: () -> Unit,
    onTogglePlay: () -> Unit,
    onNextSentence: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 26.dp)
            .clip(RoundedCornerShape(28.dp))
            .clickable(onClick = onExpand),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        tonalElevation = 8.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (state.isSynthesizing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Icon(
                            Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.width(9.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${activeVoice.name} · ${"%.2f".format(state.speed).trimEnd('0').trimEnd('.')}x",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                    if (state.sleepMode != AudiobookSleepMode.OFF) {
                        val timerText = if (state.sleepMode == AudiobookSleepMode.END_OF_CHAPTER) {
                            "本章完停"
                        } else {
                            formatCountdown(state.sleepRemainingSec)
                        }
                        Text(
                            text = "⏰ $timerText",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
                Text(
                    text = state.currentSentenceText.ifBlank { "准备朗读..." },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(onClick = onTogglePlay, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (state.isPlaying) "暂停" else "播放",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
            IconButton(onClick = onNextSentence, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "下一句",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(onClick = onExpand, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = "展开听书面板",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
            IconButton(onClick = onExit, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "退出听书",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
    }
}

/**
 * Fanqie-Novel-Style half-screen in-reader audiobook control deck.
 * Keeps the upper portion of the novel page visible with live sentence highlighting & auto page turning!
 */
@Composable
fun FanqieExpandedAudiobookPanel(
    state: AudiobookUiState,
    voices: List<VoiceProfile>,
    activeVoiceId: String,
    hasPrevChapter: Boolean,
    hasNextChapter: Boolean,
    onCollapseToReadAlong: () -> Unit,
    onExit: () -> Unit,
    onTogglePlay: () -> Unit,
    onPrevSentence: () -> Unit,
    onNextSentence: () -> Unit,
    onSeekSentence: (Int) -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSpeedChange: (Float) -> Unit,
    onSelectVoice: (VoiceProfile) -> Unit,
    onSleepModeChange: (AudiobookSleepMode) -> Unit,
    onOpenVoiceStudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    // 0 = 音色切换, 1 = 语速调节, 2 = 定时关闭
    var activeSubSection by remember { mutableIntStateOf(0) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
        tonalElevation = 10.dp,
        shadowElevation = 18.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Drag handle bar
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(38.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant)
                    .clickable(onClick = onCollapseToReadAlong)
            )

            // Header: Chapter & Engine Status + "边听边看" Collapse + Exit
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.chapterTitle.ifBlank { state.bookTitle },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val totalSent = state.sentences.size.coerceAtLeast(1)
                    Text(
                        text = "第 ${state.currentSentenceIndex + 1}/$totalSent 句 · ${state.activeEngineBadge}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Surface(
                        onClick = onCollapseToReadAlong,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(2.dp))
                            Text("边听边看", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    TextButton(
                        onClick = onExit,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("退出", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            // Chapter + Sentence Progress Slider Row
            val maxSentenceIdx = (state.sentences.size - 1).coerceAtLeast(0)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TextButton(
                    onClick = onPrevChapter,
                    enabled = hasPrevChapter,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) {
                    Text("上一章", fontSize = 12.sp)
                }
                if (maxSentenceIdx >= 1) {
                    Slider(
                        value = state.currentSentenceIndex.toFloat().coerceIn(0f, maxSentenceIdx.toFloat()),
                        onValueChange = { onSeekSentence(it.toInt()) },
                        valueRange = 0f..maxSentenceIdx.toFloat(),
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp)
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                TextButton(
                    onClick = onNextChapter,
                    enabled = hasNextChapter,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) {
                    Text("下一章", fontSize = 12.sp)
                }
            }

            // Main Fanqie Transport Controls: Timer | Prev Sentence | Big Play/Pause | Next Sentence | Speed
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Quick Timer Pill
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { activeSubSection = 2 }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        Icons.Rounded.Timer,
                        contentDescription = "定时",
                        tint = if (activeSubSection == 2 || state.sleepMode != AudiobookSleepMode.OFF) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    val timerLabel = when (state.sleepMode) {
                        AudiobookSleepMode.OFF -> "定时"
                        AudiobookSleepMode.END_OF_CHAPTER -> "本章完"
                        else -> formatCountdown(state.sleepRemainingSec)
                    }
                    Text(timerLabel, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp))
                }

                IconButton(
                    onClick = onPrevSentence,
                    enabled = state.currentSentenceIndex > 0,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一句", modifier = Modifier.size(28.dp))
                }

                // Giant Circular Play / Pause Hero Button
                Surface(
                    onClick = onTogglePlay,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    shadowElevation = 6.dp,
                    modifier = Modifier.size(58.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (state.isSynthesizing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(52.dp),
                                strokeWidth = 2.5.dp,
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.65f)
                            )
                        }
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "暂停" else "播放",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                IconButton(
                    onClick = onNextSentence,
                    enabled = state.currentSentenceIndex < maxSentenceIdx,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "下一句", modifier = Modifier.size(28.dp))
                }

                // Quick Speed Pill
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { activeSubSection = 1 }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        Icons.Rounded.Speed,
                        contentDescription = "语速",
                        tint = if (activeSubSection == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "${"%.2f".format(state.speed).trimEnd('0').trimEnd('.')}x",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // Fanqie Bottom Sub-Deck Tabs: 音色库 | 语速调节 | 定时关闭
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = activeSubSection == 0,
                    onClick = { activeSubSection = 0 },
                    leadingIcon = { Icon(Icons.Rounded.Headphones, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text("切换 AI 音色", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = activeSubSection == 1,
                    onClick = { activeSubSection = 1 },
                    leadingIcon = { Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text("语速 (${"%.2f".format(state.speed).trimEnd('0').trimEnd('.')}x)", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = activeSubSection == 2,
                    onClick = { activeSubSection = 2 },
                    leadingIcon = { Icon(Icons.Rounded.Timer, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text("定时", fontSize = 12.sp) }
                )
            }

            // Sub-Deck Body
            when (activeSubSection) {
                0 -> {
                    // Horizontal Fanqie-style Voice Cards + "+ 克隆新音色 / 导模型"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        voices.forEach { v ->
                            val selected = v.id == activeVoiceId
                            Surface(
                                onClick = { onSelectVoice(v) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                },
                                border = if (selected) {
                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                } else null,
                                modifier = Modifier.width(136.dp)
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                    Text(
                                        text = v.name,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = if (v.isBuiltIn) "内置音色" else "专属克隆音色",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = onOpenVoiceStudio,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("克隆 / 模型工坊", fontSize = 12.sp)
                        }
                    }
                }

                1 -> {
                    var draftSpeed by remember(state.speed) { mutableFloatStateOf(state.speed) }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("0.5x", style = MaterialTheme.typography.labelSmall)
                            Slider(
                                value = draftSpeed,
                                onValueChange = { draftSpeed = it },
                                onValueChangeFinished = {
                                    val snapped = (kotlin.math.round(draftSpeed * 20f) / 20f).coerceIn(0.5f, 2.5f)
                                    onSpeedChange(snapped)
                                },
                                valueRange = 0.5f..2.5f,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp)
                                    .height(26.dp)
                            )
                            Text("2.5x", style = MaterialTheme.typography.labelSmall)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0.75f, 1.0f, 1.15f, 1.25f, 1.5f, 1.75f, 2.0f).forEach { sp ->
                                FilterChip(
                                    selected = kotlin.math.abs(state.speed - sp) < 0.03f,
                                    onClick = { onSpeedChange(sp) },
                                    label = { Text("${sp}x", fontSize = 12.sp) }
                                )
                            }
                        }
                    }
                }

                2 -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AudiobookSleepMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.sleepMode == mode,
                                onClick = { onSleepModeChange(mode) },
                                label = { Text(mode.label, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatCountdown(totalSec: Int): String {
    val s = totalSec.coerceAtLeast(0)
    val m = s / 60
    val rem = s % 60
    return "%02d:%02d".format(m, rem)
}
