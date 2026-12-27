package com.hanversion.bilimusic.android.ui.screens

import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.hanversion.bilimusic.android.data.DownloadState
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.ui.components.ArtworkFill
import com.hanversion.bilimusic.android.ui.components.CommentsSheet
import com.hanversion.bilimusic.android.ui.components.LyricsMatchSheet
import com.hanversion.bilimusic.android.ui.components.LyricsPanel
import com.hanversion.bilimusic.android.ui.components.PlayerTransport
import com.hanversion.bilimusic.android.ui.components.isWideLayout
import com.hanversion.bilimusic.android.ui.theme.BiliPink
import com.hanversion.bilimusic.android.ui.viewmodel.LyricsUiState
import com.hanversion.bilimusic.android.ui.viewmodel.NowPlayingViewModel

@Composable
internal fun NowPlayingScreen(
    onCollapse: () -> Unit,
    onOpenQueue: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NowPlayingViewModel = hiltViewModel(),
) {
    val player = viewModel.player
    val state by player.state.collectAsStateWithLifecycle()
    val lyrics = viewModel.lyrics
    val lyricsState by lyrics.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadStates.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val track = state.currentTrack
    if (track == null) {
        LaunchedEffect(Unit) { onCollapse() }
        return
    }

    var showLyrics by rememberSaveable(settings.showLyrics) { mutableStateOf(settings.showLyrics) }
    var matchOpen by rememberSaveable(track.playbackKey) { mutableStateOf(false) }
    var commentsOpen by rememberSaveable(track.id) { mutableStateOf(false) }
    val openMatch = { showLyrics = true; matchOpen = true }
    LaunchedEffect(track, showLyrics) {
        if (showLyrics) lyrics.show(track)
    }
    val download = downloads[track.id]

    Surface(modifier.fillMaxSize(), color = Color(0xFF15151A), contentColor = Color.White) {
        PlayerBackdrop(track.coverUrl)
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            PlayerHeader(
                showLyrics = showLyrics,
                onCollapse = onCollapse,
                onLyrics = { showLyrics = !showLyrics },
                onQueue = onOpenQueue,
                onComments = { commentsOpen = true },
                onMatch = openMatch,
                onMore = { onTrackMenu(track) },
            )
            PlayerLayout(
                track = track,
                showLyrics = showLyrics,
                onShowLyrics = { showLyrics = true },
                lyrics = { wide ->
                    LyricsPanel(
                        state = lyricsState.takeIf { it.key == track.playbackKey } ?: LyricsUiState(loading = true),
                        positionMs = state.progressMs,
                        onSeek = player::seekTo,
                        onMatch = openMatch,
                        onRetry = lyrics::retry,
                        modifier = Modifier.fillMaxSize(),
                        showSource = wide,
                    )
                },
                transport = { compact ->
                    PlayerTransport(
                        state = state,
                        isFavorite = favorites.any { it.id == track.id },
                        downloading = download is DownloadState.Downloading || download is DownloadState.Queued,
                        compact = compact,
                        onPlay = player::togglePlay,
                        onPrevious = player::previous,
                        onNext = player::next,
                        onShuffle = player::toggleShuffled,
                        onRepeat = player::cycleRepeatMode,
                        onSeek = player::seekTo,
                        onVolume = player::setVolume,
                        onLike = { player.toggleLike(track) },
                        onDownload = { player.download(track) },
                        onOpenVideo = {
                            runCatching { uriHandler.openUri(track.videoPageUrl) }
                                .onFailure { player.showToast("无法打开原视频") }
                        },
                    )
                },
            )
        }
    }
    if (matchOpen) {
        LyricsMatchSheet(track, lyrics, lyricsState, onDismiss = { matchOpen = false })
    }
    if (commentsOpen) {
        LaunchedEffect(track.id) { viewModel.loadComments(track) }
        val comments by viewModel.comments.collectAsStateWithLifecycle()
        CommentsSheet(comments, onDismiss = { commentsOpen = false }, onRetry = { viewModel.loadComments(track) })
    }
}

@Composable
private fun PlayerBackdrop(coverUrl: String) {
    Box(Modifier.fillMaxSize()) {
        if (coverUrl.isNotBlank()) {
            val context = LocalContext.current
            val image = remember(context, coverUrl) {
                ImageRequest.Builder(context).data(coverUrl)
                    .size(if (Build.VERSION.SDK_INT >= 31) 144 else 12)
                    .precision(Precision.EXACT)
                    .build()
            }
            AsyncImage(
                model = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(56.dp),
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color(0x8A07070E), Color(0xB212101C), Color(0xEC07070A))),
            ),
        )
    }
}

@Composable
internal fun PlayerHeader(
    showLyrics: Boolean,
    onCollapse: () -> Unit,
    onLyrics: () -> Unit,
    onQueue: () -> Unit,
    onComments: () -> Unit,
    onMatch: () -> Unit,
    onMore: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tight = maxWidth < 340.dp || maxHeight < 480.dp
        Row(
            Modifier.fillMaxWidth().padding(horizontal = if (tight) 6.dp else 16.dp, vertical = if (tight) 0.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassButton(Icons.Rounded.KeyboardArrowDown, "收起", onCollapse)
            Spacer(Modifier.weight(1f))
            GlassButton(Icons.AutoMirrored.Rounded.FormatAlignLeft, "切换歌词", onLyrics, showLyrics)
            GlassButton(Icons.AutoMirrored.Rounded.QueueMusic, "播放队列", onQueue)
            GlassButton(Icons.Rounded.ChatBubbleOutline, "评论", onComments)
            GlassButton(Icons.Rounded.Subtitles, "歌词匹配", onMatch)
            GlassButton(Icons.Rounded.MoreHoriz, "更多操作", onMore)
        }
    }
}

@Composable
private fun GlassButton(icon: ImageVector, label: String, onClick: () -> Unit, active: Boolean? = null) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.semantics {
            if (active != null) stateDescription = if (active) "歌词" else "封面"
        },
    ) {
        Box(
            Modifier.size(36.dp)
                .background(Color.White.copy(alpha = if (active == true) 0.25f else 0.14f), CircleShape)
                .border(0.6.dp, Color.White.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, Modifier.size(20.dp), tint = if (active == true) BiliPink else Color.White)
        }
    }
}

@Composable
internal fun PlayerLayout(
    track: Track,
    showLyrics: Boolean,
    onShowLyrics: () -> Unit,
    lyrics: @Composable (wide: Boolean) -> Unit,
    transport: @Composable (compact: Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val scale = LocalDensity.current.fontScale
        val wide = isWideLayout
        val short = maxHeight < 480.dp || scale > 1.35f
        val sideBySide = wide && showLyrics && maxHeight >= 520.dp && scale <= 1.35f
        val info: @Composable () -> Unit = {
            Column(
                Modifier.widthIn(max = 380.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                TrackTitle(track, showLyrics, short)
                transport(short)
            }
        }
        if (wide) {
            Row(
                Modifier.widthIn(max = 1060.dp).fillMaxSize()
                    .padding(horizontal = if (maxWidth < 640.dp) 12.dp else 32.dp, vertical = if (short) 0.dp else 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (short) 16.dp else 36.dp),
            ) {
                if (sideBySide) {
                    Column(
                        Modifier.weight(0.94f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        PlayerCover(track, onShowLyrics, Modifier.weight(1f, fill = false))
                        Spacer(Modifier.height(18.dp))
                        info()
                    }
                    Box(Modifier.weight(1.06f)) { lyrics(true) }
                } else {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (showLyrics) lyrics(!short) else PlayerCover(track, onShowLyrics)
                    }
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) { info() }
                }
            }
        } else {
            val scroll = maxHeight < 340.dp || (scale > 1.5f && maxHeight < 520.dp)
            val inset = ((maxWidth - 268.dp) / 2).coerceIn(6.dp, 24.dp)
            val coverWidth = (maxWidth - 112.dp).coerceIn(120.dp, 250.dp)
            val container = if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier
            Column(
                Modifier.fillMaxSize().then(container).padding(horizontal = inset)
                    .padding(top = if (short) 0.dp else 8.dp, bottom = if (short) 4.dp else 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Crossfade(
                    targetState = showLyrics,
                    modifier = if (scroll) Modifier.height(164.dp) else Modifier.weight(1f),
                    animationSpec = tween(210),
                    label = "封面与歌词",
                ) { visible ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (visible) {
                            lyrics(false)
                        } else {
                            PlayerCover(track, onShowLyrics, Modifier.widthIn(max = coverWidth))
                        }
                    }
                }
                Spacer(Modifier.height(if (short) 6.dp else 16.dp))
                info()
            }
        }
    }
}

@Composable
private fun PlayerCover(track: Track, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val radius = 24.dp
    val shape = RoundedCornerShape(radius)
    ArtworkFill(
        url = track.coverUrl,
        cornerRadius = radius,
        modifier = modifier.sizeIn(maxWidth = 420.dp, maxHeight = 420.dp)
            .aspectRatio(1f).shadow(18.dp, shape).clip(shape)
            .clickable(onClickLabel = "显示歌词", onClick = onClick),
    )
}

@Composable
private fun TrackTitle(track: Track, showLyrics: Boolean, compact: Boolean) {
    val small = compact || showLyrics
    Text(
        track.title.ifBlank { "未命名视频" },
        style = TextStyle(lineBreak = LineBreak.Heading),
        fontSize = if (small) 18.sp else 21.sp,
        lineHeight = if (small) 24.sp else 27.sp,
        fontWeight = FontWeight.Bold,
        color = Color.White,
        textAlign = TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
        maxLines = if (compact) 1 else 2,
    )
    Text(
        track.artist.ifBlank { "Bilibili 用户" },
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = Color.White.copy(alpha = 0.7f),
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 4.dp, bottom = if (compact) 0.dp else 8.dp),
    )
}
