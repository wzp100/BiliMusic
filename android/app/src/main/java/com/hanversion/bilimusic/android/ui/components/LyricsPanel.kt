package com.hanversion.bilimusic.android.ui.components

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanversion.bilimusic.android.data.LyricResult
import com.hanversion.bilimusic.android.ui.viewmodel.LyricsUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
internal fun LyricsPanel(
    state: LyricsUiState,
    positionMs: Long,
    onSeek: (Long) -> Unit,
    onMatch: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    showSource: Boolean = false,
) {
    val result = state.result
    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        when {
            state.loading -> CircularProgressIndicator(Modifier.size(30.dp), color = Color.White, strokeWidth = 2.dp)
            result == null || result.lines.isEmpty() -> Column(
                Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    state.error ?: if (result?.instrumental == true) "纯音乐，请欣赏" else "暂时没有匹配到歌词",
                    color = Color.White.copy(alpha = 0.75f),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onMatch) { Text("手动搜索歌词") }
                    TextButton(onClick = onRetry) { Text("重试", color = Color.White) }
                }
            }
            else -> Column(Modifier.fillMaxSize()) {
                if (showSource) {
                    Text(
                        listOf("歌词", result.trackName, result.artistName).filter { it.isNotBlank() }.joinToString("  ·  "),
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                key(state.key, result.sourceId) {
                    LyricsList(result, positionMs, onSeek, Modifier.weight(1f))
                }
                val hint = state.error ?: if (!result.synced) "该版本没有逐行时间轴" else null
                if (hint != null) {
                    Text(
                        hint,
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private val lyricFade = Brush.verticalGradient(
    0f to Color.Transparent, 0.1f to Color.Black, 0.9f to Color.Black, 1f to Color.Transparent,
)

@Composable
private fun LyricsList(
    result: LyricResult,
    positionMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier,
) {
    val active = result.activeLineAt(positionMs)
    val list = rememberLazyListState()
    val dragging by list.interactionSource.collectIsDraggedAsState()
    var browsing by remember { mutableStateOf(false) }
    var positioned by remember { mutableStateOf(false) }

    LaunchedEffect(dragging) {
        if (dragging) {
            browsing = true
        } else if (browsing) {
            snapshotFlow { list.isScrollInProgress }.first { !it }
            delay(3500)
            browsing = false
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val padding = if (result.synced) maxHeight / 2 else maxHeight * 0.09f
        LaunchedEffect(active, browsing, maxWidth, maxHeight, fontScale) {
            if (!result.synced || browsing || dragging) return@LaunchedEffect
            withFrameNanos { }
            if (active < 0) {
                list.scrollToItem(0)
                return@LaunchedEffect
            }
            val jump = !positioned || list.layoutInfo.visibleItemsInfo.none { it.index == active }
            if (jump) list.scrollToItem(active)
            val layout = list.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.index == active } ?: return@LaunchedEffect
            val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
            val distance = item.offset + minOf(item.size, layout.viewportSize.height) / 2f - center
            if (jump) list.scrollBy(distance) else list.animateScrollBy(distance, tween(320))
            positioned = true
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(lyricFade, blendMode = BlendMode.DstIn)
                },
            state = list,
            contentPadding = PaddingValues(vertical = padding),
        ) {
            itemsIndexed(result.lines) { index, line ->
                val current = index == active
                val seek = if (result.synced) Modifier.clickable(onClickLabel = "跳到这一句") {
                    browsing = false
                    onSeek(line.positionMs)
                } else Modifier
                Text(
                    text = line.text,
                    style = TextStyle(lineBreak = LineBreak.Heading),
                    fontSize = if (current) 21.sp else 17.sp,
                    lineHeight = if (current) 29.sp else 25.sp,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                    color = Color.White.copy(alpha = when {
                        current -> 1f
                        !result.synced -> 0.82f
                        else -> 0.5f
                    }),
                    modifier = Modifier.fillMaxWidth().then(seek)
                        .semantics { selected = current }
                        .padding(vertical = 9.dp, horizontal = 2.dp),
                )
            }
        }
        if (browsing && result.synced && !dragging) {
            Text(
                "回到当前行",
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .background(Color(0xE6414148), CircleShape)
                    .clickable { browsing = false }
                    .padding(vertical = 10.dp, horizontal = 16.dp),
            )
        }
    }
}
