package com.hanversion.bilimusic.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanversion.bilimusic.android.core.formatTimecode
import com.hanversion.bilimusic.android.model.RepeatMode
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.theme.BiliPink
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
internal fun PlayerTransport(
    state: PlayerState,
    isFavorite: Boolean,
    downloading: Boolean,
    compact: Boolean,
    onPlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onShuffle: () -> Unit,
    onRepeat: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolume: (Float) -> Unit,
    onLike: () -> Unit,
    onDownload: () -> Unit,
    onOpenVideo: () -> Unit,
) {
    val track = state.currentTrack ?: return
    val duration = state.knownDurationMs
    var scrubbing by remember(track.id, track.cid) { mutableStateOf<Float?>(null) }
    val position = scrubbing?.let { (it * duration).roundToLong() } ?: state.progressMs
    val value = if (duration > 0) position.toFloat() / duration else 0f
    val secondary = Color.White.copy(alpha = 0.72f)
    PlayerSlider(
        value = value,
        onChange = { scrubbing = it },
        onFinish = {
            scrubbing?.let { onSeek((it * duration).roundToLong()) }
            scrubbing = null
        },
        enabled = duration > 0,
        label = "播放进度",
        modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth(),
    )
    Row(
        Modifier.widthIn(max = 360.dp).fillMaxWidth().padding(bottom = if (compact) 0.dp else 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TimeLabel(if (position <= 0) "0:00" else formatTimecode(position / 1000.0))
        TimeLabel(when {
            duration <= 0 -> "--:--"
            position >= duration -> "-0:00"
            else -> "-${formatTimecode((duration - position) / 1000.0)}"
        })
    }
    Row(
        Modifier.widthIn(max = 330.dp).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(
            onClick = onShuffle,
            modifier = Modifier.semantics { stateDescription = if (state.isShuffled) "已开启" else "已关闭" },
        ) {
            Icon(Icons.Rounded.Shuffle, "随机播放", Modifier.size(21.dp), tint = if (state.isShuffled) BiliPink else Color.White)
        }
        IconButton(onClick = onPrevious) {
            Icon(Icons.Rounded.FastRewind, "上一首", Modifier.size(32.dp), tint = Color.White)
        }
        IconButton(
            onClick = onPlay,
            modifier = Modifier.size(if (compact) 52.dp else 58.dp).background(Color.White, CircleShape),
        ) {
            if (state.isLoading) {
                CircularProgressIndicator(
                    Modifier.size(22.dp).semantics { contentDescription = "正在缓冲" },
                    strokeWidth = 2.dp,
                    color = Color.Black,
                )
            } else {
                Icon(
                    if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (state.isPlaying) "暂停" else "播放",
                    Modifier.size(32.dp),
                    tint = Color.Black,
                )
            }
        }
        IconButton(onClick = onNext) {
            Icon(Icons.Rounded.FastForward, "下一首", Modifier.size(32.dp), tint = Color.White)
        }
        IconButton(
            onClick = onRepeat,
            modifier = Modifier.semantics {
                stateDescription = when (state.repeatMode) {
                    RepeatMode.NONE -> "顺序播放"
                    RepeatMode.ALL -> "列表循环"
                    RepeatMode.ONE -> "单曲循环"
                }
            },
        ) {
            Icon(
                if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                "循环模式",
                Modifier.size(21.dp),
                tint = if (state.repeatMode == RepeatMode.NONE) Color.White else BiliPink,
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(top = if (compact) 0.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onLike) {
            Icon(
                if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (isFavorite) "取消喜欢" else "喜欢",
                Modifier.size(21.dp),
                tint = if (isFavorite) BiliPink else secondary,
            )
        }
        Icon(
            if (state.volume <= 0) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeDown,
            null,
            Modifier.size(18.dp),
            tint = secondary,
        )
        PlayerSlider(
            value = state.volume,
            label = "应用音量",
            onChange = onVolume,
            small = true,
            modifier = Modifier.weight(1f).padding(horizontal = 5.dp),
        )
        IconButton(onClick = onDownload, enabled = !downloading) {
            if (downloading) CircularProgressIndicator(Modifier.size(18.dp), color = secondary, strokeWidth = 2.dp)
            else Icon(Icons.Rounded.Download, "下载", Modifier.size(20.dp), tint = secondary)
        }
        if (track.hasVideo) {
            IconButton(onClick = onOpenVideo) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, "打开原视频", Modifier.size(19.dp), tint = secondary)
            }
        }
    }
    if (!compact || !state.error.isNullOrBlank()) {
        Text(
            state.error ?: "应用音量 ${(state.volume * 100).roundToInt()}%",
            color = if (state.error != null) Color(0xFFFFC48B) else Color.White.copy(alpha = 0.55f),
            fontSize = 11.sp,
            lineHeight = 15.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TimeLabel(value: String) {
    Text(
        value,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        color = Color.White.copy(alpha = 0.65f),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerSlider(
    value: Float,
    label: String,
    onChange: (Float) -> Unit,
    modifier: Modifier,
    onFinish: (() -> Unit)? = null,
    enabled: Boolean = true,
    small: Boolean = false,
) {
    val fill = Color.White.copy(alpha = if (small) 0.78f else 1f)
    Slider(
        value = value.coerceIn(0f, 1f),
        onValueChange = onChange,
        onValueChangeFinished = onFinish,
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = label },
        thumb = {
            Box(
                (if (small) Modifier.size(22.dp, 15.dp) else Modifier.size(30.dp, 20.dp))
                    .background(if (enabled) Color.White else Color.Gray, CircleShape),
            )
        },
        track = { slider ->
            Box(
                Modifier.fillMaxWidth().height(if (small) 4.dp else 5.dp)
                    .background(Color.White.copy(alpha = 0.2f), CircleShape),
            ) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(slider.value.coerceIn(0f, 1f)).background(fill, CircleShape))
            }
        },
    )
}
