package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Comment
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hanversion.bilimusic.android.core.formatTimecode
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.DownloadManager
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.data.LyricCandidate
import com.hanversion.bilimusic.android.data.LyricResult
import com.hanversion.bilimusic.android.data.LyricsService
import com.hanversion.bilimusic.android.data.OfficialSubtitleOption
import com.hanversion.bilimusic.android.model.RepeatMode
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.model.VideoComment
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.components.ArtworkFill
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NowPlayingViewModel @Inject constructor(
    private val player: PlayerController,
    private val library: LibraryStore,
    private val downloads: DownloadManager,
    private val lyrics: LyricsService,
    private val api: BiliApi,
) : ViewModel() {

    data class LyricsUiState(
        val result: LyricResult? = null,
        val loading: Boolean = false,
        val candidates: List<LyricCandidate> = emptyList(),
        val subtitleOptions: List<OfficialSubtitleOption> = emptyList(),
        val searching: Boolean = false,
    )

    data class CommentsUiState(
        val items: List<VideoComment> = emptyList(),
        val total: Long = 0,
        val loading: Boolean = false,
        val error: String? = null,
    )

    val playerState: StateFlow<PlayerState> = player.state
    val favorites = library.favorites
    val settings = library.settings
    val downloadStates = downloads.states

    private val _lyrics = MutableStateFlow(LyricsUiState())
    val lyricsState: StateFlow<LyricsUiState> = _lyrics.asStateFlow()

    private val _comments = MutableStateFlow(CommentsUiState())
    val comments: StateFlow<CommentsUiState> = _comments.asStateFlow()

    private var loadedKey: String? = null

    init {
        viewModelScope.launch {
            player.state
                .map { it.currentTrack }
                .distinctUntilChangedBy { it?.id }
                .collect { track ->
                    if (track == null) {
                        loadedKey = null
                        _lyrics.value = LyricsUiState()
                        _comments.value = CommentsUiState()
                    } else {
                        loadLyrics(track)
                    }
                }
        }
    }

    fun togglePlay() = player.togglePlay()
    fun next() = player.next()
    fun previous() = player.previous()
    fun seekTo(positionMs: Long) = player.seekTo(positionMs)
    fun toggleShuffle() = player.toggleShuffled()
    fun cycleRepeat() = player.cycleRepeatMode()
    fun toggleLike(track: Track) = player.toggleLike(track)
    fun download(track: Track) {
        if (downloads.isDownloaded(track)) {
            player.showToast("这首歌已在本地下载")
        } else {
            downloads.download(track)
            player.showToast("已开始下载")
        }
    }

    private fun loadLyrics(track: Track) {
        val key = "${track.id}:${track.cid.orEmpty()}"
        if (loadedKey == key) return
        loadedKey = key
        viewModelScope.launch {
            _lyrics.value = LyricsUiState(loading = true)
            val result = runCatching { lyrics.lyric(track) }.getOrNull()
            _lyrics.update { it.copy(result = result, loading = false) }
        }
    }

    fun searchCandidates(keyword: String) {
        if (keyword.trim().isEmpty()) return
        viewModelScope.launch {
            _lyrics.update { it.copy(searching = true) }
            val list = runCatching { lyrics.searchCandidates(keyword) }.getOrDefault(emptyList())
            _lyrics.update { it.copy(candidates = list, searching = false) }
        }
    }

    fun chooseCandidate(candidate: LyricCandidate) {
        val track = playerState.value.currentTrack ?: return
        viewModelScope.launch {
            val result = runCatching { lyrics.chooseCandidate(candidate, track) }.getOrNull()
            _lyrics.update { it.copy(result = result ?: it.result, candidates = emptyList()) }
        }
    }

    fun loadSubtitleOptions() {
        val track = playerState.value.currentTrack ?: return
        viewModelScope.launch {
            val options = runCatching { lyrics.officialSubtitleOptions(track) }.getOrDefault(emptyList())
            _lyrics.update { it.copy(subtitleOptions = options) }
        }
    }

    fun chooseSubtitle(option: OfficialSubtitleOption) {
        val track = playerState.value.currentTrack ?: return
        viewModelScope.launch {
            val result = runCatching { lyrics.chooseOfficialSubtitle(option.id, track) }.getOrNull()
            _lyrics.update { it.copy(result = result ?: it.result) }
        }
    }

    fun loadComments() {
        val aid = playerState.value.currentTrack?.aid?.toLongOrNull() ?: return
        viewModelScope.launch {
            _comments.update { it.copy(loading = true, error = null) }
            runCatching { api.comments(aid) }
                .onSuccess { page -> _comments.value = CommentsUiState(items = page.items, total = page.total) }
                .onFailure { error -> _comments.update { it.copy(loading = false, error = error.userMessage()) } }
        }
    }
}

/** 全屏播放页：封面 / 歌词、进度、控制与歌词匹配。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    onCollapse: () -> Unit,
    onOpenQueue: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NowPlayingViewModel = hiltViewModel(),
) {
    val state by viewModel.playerState.collectAsStateWithLifecycle()
    val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val track = state.currentTrack

    var showLyrics by rememberSaveable { mutableStateOf(settings.showLyrics) }
    var showMatchSheet by remember { mutableStateOf(false) }
    var showCommentsSheet by remember { mutableStateOf(false) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }

    if (track == null) {
        Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            IconButton(onClick = onCollapse, modifier = Modifier.statusBarsPadding().padding(8.dp)) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "收起")
            }
        }
        return
    }

    val durationMs = state.durationMs.takeIf { it > 0 } ?: (track.duration * 1000).toLong()
    val progress = if (durationMs > 0) state.progressMs.toFloat() / durationMs else 0f
    val isFavorite = favorites.any { it.id == track.id }
    val isDownloading = downloadStates.containsKey(track.id)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (track.coverUrl.isNotEmpty()) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(track.coverUrl).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(48.dp)
                    .alpha(0.5f),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Black.copy(alpha = 0.2f),
                            MaterialTheme.colorScheme.background.copy(alpha = 0.8f),
                            MaterialTheme.colorScheme.background,
                        ),
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCollapse) {
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "收起")
                }
                Text(
                    text = "正在播放",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                )
                IconButton(onClick = { onTrackMenu(track) }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "更多操作")
                }
            }

            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                if (showLyrics) {
                    LyricsPanel(
                        lyricsState = lyricsState,
                        progressSeconds = state.progressMs / 1000.0,
                        onSeek = { seconds -> viewModel.seekTo((seconds * 1000).toLong()) },
                        onOpenMatch = {
                            viewModel.loadSubtitleOptions()
                            showMatchSheet = true
                        },
                    )
                } else {
                    ArtworkFill(
                        url = track.coverUrl,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .padding(12.dp),
                        cornerRadius = 20.dp,
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title.ifEmpty { "未命名视频" },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.albumTitle?.let { "${track.artist} · $it" } ?: track.artist.ifEmpty { "Bilibili 用户" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { viewModel.toggleLike(track) }) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (isFavorite) "取消喜欢" else "喜欢",
                        tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            state.error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Slider(
                value = (scrubbing ?: progress).coerceIn(0f, 1f),
                onValueChange = { scrubbing = it },
                onValueChangeFinished = {
                    scrubbing?.let { viewModel.seekTo((it * durationMs).toLong()) }
                    scrubbing = null
                },
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = formatTimecode(((scrubbing ?: progress) * durationMs / 1000.0)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = formatTimecode(durationMs / 1000.0),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = viewModel::toggleShuffle) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = "随机播放",
                        tint = if (state.isShuffled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = viewModel::previous, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一首", modifier = Modifier.size(32.dp))
                }
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable(onClick = viewModel::togglePlay),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "暂停" else "播放",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
                IconButton(onClick = viewModel::next, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "下一首", modifier = Modifier.size(32.dp))
                }
                IconButton(onClick = viewModel::cycleRepeat) {
                    Icon(
                        imageVector = if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        contentDescription = "循环模式",
                        tint = if (state.repeatMode == RepeatMode.NONE) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                IconButton(onClick = { showLyrics = !showLyrics }) {
                    Icon(
                        imageVector = Icons.Rounded.Lyrics,
                        contentDescription = "歌词",
                        tint = if (showLyrics) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { viewModel.download(track) }) {
                    if (isDownloading) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Download, contentDescription = "下载")
                    }
                }
                IconButton(
                    onClick = {
                        viewModel.loadComments()
                        showCommentsSheet = true
                    },
                ) {
                    Icon(Icons.Rounded.Comment, contentDescription = "评论")
                }
                IconButton(onClick = onOpenQueue) {
                    Icon(Icons.Rounded.QueueMusic, contentDescription = "播放队列")
                }
            }
        }
    }

    if (showMatchSheet) {
        LyricsMatchSheet(
            track = track,
            lyricsState = lyricsState,
            onDismiss = { showMatchSheet = false },
            onSearch = viewModel::searchCandidates,
            onChooseCandidate = viewModel::chooseCandidate,
            onChooseSubtitle = viewModel::chooseSubtitle,
        )
    }
    if (showCommentsSheet) {
        CommentsSheet(
            state = viewModel.comments.collectAsStateWithLifecycle().value,
            onDismiss = { showCommentsSheet = false },
        )
    }
}

@Composable
private fun LyricsPanel(
    lyricsState: NowPlayingViewModel.LyricsUiState,
    progressSeconds: Double,
    onSeek: (Double) -> Unit,
    onOpenMatch: () -> Unit,
) {
    val result = lyricsState.result
    when {
        lyricsState.loading -> CircularProgressIndicator()
        result == null || result.lines.isEmpty() -> Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "暂无歌词",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onOpenMatch) { Text("手动匹配歌词") }
        }
        else -> {
            val listState = rememberLazyListState()
            val activeIndex = result.lines.indexOfLast { it.time <= progressSeconds }
            LaunchedEffect(activeIndex) {
                if (activeIndex >= 0) listState.animateScrollToItem(maxOf(0, activeIndex - 2))
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                itemsIndexed(result.lines) { index, line ->
                    val active = index == activeIndex
                    Text(
                        text = line.text,
                        style = if (active) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSeek(line.time) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
                item {
                    TextButtonRow(onOpenMatch)
                }
            }
        }
    }
}

@Composable
private fun TextButtonRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        androidx.compose.material3.TextButton(onClick = onClick) {
            Icon(Icons.Rounded.Tune, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("歌词匹配")
        }
    }
}

/** 手动歌词匹配：搜索网络歌词候选，或选择 B 站官方字幕。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricsMatchSheet(
    track: Track,
    lyricsState: NowPlayingViewModel.LyricsUiState,
    onDismiss: () -> Unit,
    onSearch: (String) -> Unit,
    onChooseCandidate: (LyricCandidate) -> Unit,
    onChooseSubtitle: (OfficialSubtitleOption) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var keyword by remember { mutableStateOf(track.title) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(text = "歌词匹配", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text("搜索关键词") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { onSearch(keyword) }, enabled = !lyricsState.searching) {
                    Icon(Icons.Rounded.Search, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("搜索")
                }
            }
            if (lyricsState.searching) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp) }
            }
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                if (lyricsState.subtitleOptions.isNotEmpty()) {
                    item {
                        Text(
                            text = "B 站官方字幕",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    items(lyricsState.subtitleOptions, key = { it.id }) { option ->
                        ListItem(
                            headlineContent = { Text(option.label) },
                            modifier = Modifier.clickable {
                                onChooseSubtitle(option)
                                onDismiss()
                            },
                        )
                    }
                }
                if (lyricsState.candidates.isNotEmpty()) {
                    item {
                        Text(
                            text = "网络歌词候选",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    items(lyricsState.candidates, key = { it.id }) { candidate ->
                        ListItem(
                            headlineContent = {
                                Text(candidate.trackName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                Text(
                                    text = "${candidate.artistName} · ${formatTimecode(candidate.duration)}",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            modifier = Modifier.clickable {
                                onChooseCandidate(candidate)
                                onDismiss()
                            },
                        )
                    }
                }
                if (lyricsState.candidates.isEmpty() && lyricsState.subtitleOptions.isEmpty() && !lyricsState.searching) {
                    item {
                        Text(
                            text = "输入歌名或歌手后搜索，也可以直接选用 B 站官方字幕。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommentsSheet(
    state: NowPlayingViewModel.CommentsUiState,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                text = if (state.total > 0) "评论 ${state.total}" else "评论",
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            when {
                state.loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }
                state.error != null -> Text(
                    text = state.error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                state.items.isEmpty() -> Text(
                    text = "还没有评论",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    items(state.items, key = { it.id }) { comment ->
                        ListItem(
                            headlineContent = {
                                Text(comment.author, style = MaterialTheme.typography.labelLarge)
                            },
                            supportingContent = { Text(comment.message) },
                            leadingContent = {
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current)
                                        .data(comment.avatar)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
