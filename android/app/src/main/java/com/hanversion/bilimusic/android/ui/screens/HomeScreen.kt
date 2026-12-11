package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.formatCount
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.model.MusicSong
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.model.VideoInfo
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.components.ArtworkFill
import com.hanversion.bilimusic.android.ui.components.ErrorBox
import com.hanversion.bilimusic.android.ui.components.LoadMoreFooter
import com.hanversion.bilimusic.android.ui.components.LoadingBox
import com.hanversion.bilimusic.android.ui.components.SectionHeader
import com.hanversion.bilimusic.android.ui.components.TrackRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val api: BiliApi,
    private val player: PlayerController,
) : ViewModel() {

    data class UiState(
        val ranking: List<VideoInfo> = emptyList(),
        val hotSongs: List<MusicSong> = emptyList(),
        val newSongs: List<MusicSong> = emptyList(),
        val channel: List<VideoInfo> = emptyList(),
        val loading: Boolean = true,
        val error: String? = null,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = true,
    )

    private data class HomeData(
        val ranking: List<VideoInfo>,
        val channel: List<VideoInfo>,
        val hotSongs: List<MusicSong>,
        val newSongs: List<MusicSong>,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val playerState: StateFlow<PlayerState> = player.state

    private var page = 1

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = it.channel.isEmpty(), error = null) }
            try {
                val data = coroutineScope {
                    val ranking = async { api.musicRanking() }
                    val channel = async { api.musicChannel(1) }
                    val hot = async { runCatching { api.comprehensiveRank() }.getOrDefault(emptyList()) }
                    val fresh = async { runCatching { api.newSongs() }.getOrDefault(emptyList()) }
                    HomeData(ranking.await(), channel.await(), hot.await(), fresh.await())
                }
                page = 1
                _state.update {
                    it.copy(
                        ranking = data.ranking,
                        channel = data.channel,
                        hotSongs = data.hotSongs,
                        newSongs = data.newSongs,
                        loading = false,
                        error = null,
                        hasMore = data.channel.isNotEmpty(),
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(loading = false, error = error.userMessage()) }
            }
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.loadingMore || !current.hasMore || current.loading) return
        viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            try {
                page += 1
                val more = api.musicChannel(page)
                val known = _state.value.channel.mapTo(HashSet()) { it.bvid }
                val fresh = more.filter { known.add(it.bvid) }
                _state.update {
                    it.copy(
                        channel = it.channel + fresh,
                        loadingMore = false,
                        hasMore = more.isNotEmpty(),
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(loadingMore = false, hasMore = false) }
            }
        }
    }

    fun play(track: Track) = player.play(track)

    fun playAll(tracks: List<Track>) = player.playAll(tracks)
}

/** 首页：排行榜、热歌榜、新歌速递与音乐频道推荐。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenSearch: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    onOpenUser: (Long, String) -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("BiliMusic") },
                actions = {
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Rounded.Search, contentDescription = "搜索")
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.loading -> LoadingBox(Modifier.padding(padding))
            state.error != null && state.channel.isEmpty() && state.ranking.isEmpty() ->
                ErrorBox(state.error.orEmpty(), viewModel::refresh, Modifier.padding(padding))
            else -> LazyColumn(modifier = Modifier.padding(padding)) {
                item { SectionHeader("音乐区排行榜", subtitle = "B 站音乐区实时热度") }
                item {
                    LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp)) {
                        items(state.ranking, key = { it.bvid }) { video ->
                            VideoCard(
                                video = video,
                                onClick = { viewModel.play(video.toTrack()) },
                                onMenu = { onTrackMenu(video.toTrack()) },
                            )
                        }
                    }
                }
                if (state.hotSongs.isNotEmpty()) {
                    item { SectionHeader("热歌榜", subtitle = "音乐中心综合榜") }
                    item {
                        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp)) {
                            items(state.hotSongs, key = { "${it.bvid}:${it.cid}" }) { song ->
                                SongCard(
                                    song = song,
                                    onClick = { viewModel.play(song.toTrack()) },
                                    onMenu = { onTrackMenu(song.toTrack()) },
                                )
                            }
                        }
                    }
                }
                if (state.newSongs.isNotEmpty()) {
                    item { SectionHeader("新歌速递") }
                    item {
                        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp)) {
                            items(state.newSongs, key = { "${it.bvid}:${it.cid}" }) { song ->
                                SongCard(
                                    song = song,
                                    onClick = { viewModel.play(song.toTrack()) },
                                    onMenu = { onTrackMenu(song.toTrack()) },
                                )
                            }
                        }
                    }
                }
                item {
                    SectionHeader(
                        title = "音乐频道",
                        subtitle = "为你推荐",
                        actionLabel = "播放全部",
                        onAction = { viewModel.playAll(state.channel.map { it.toTrack() }) },
                    )
                }
                items(state.channel, key = { it.bvid }) { video ->
                    val track = video.toTrack()
                    TrackRow(
                        track = track,
                        onClick = { viewModel.play(track) },
                        onMenu = { onTrackMenu(track) },
                        isPlaying = playerState.currentTrack?.id == track.id,
                    )
                }
                item {
                    LoadMoreFooter(
                        loading = state.loadingMore,
                        hasMore = state.hasMore,
                        onLoadMore = viewModel::loadMore,
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoCard(
    video: VideoInfo,
    onClick: () -> Unit,
    onMenu: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(150.dp)
            .padding(end = 12.dp)
            .clickable(onClick = onClick),
    ) {
        ArtworkFill(
            url = video.pic,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = video.title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${video.ownerName} · ${formatCount(video.view)}次播放",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SongCard(
    song: MusicSong,
    onClick: () -> Unit,
    onMenu: () -> Unit,
) {
    Row(
        modifier = Modifier
            .width(240.dp)
            .padding(end = 12.dp)
            .clickable(onClick = onClick),
    ) {
        ArtworkFill(url = song.coverUrl, modifier = Modifier.width(64.dp).height(64.dp))
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title.ifEmpty { "未命名歌曲" },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (song.album.isNotEmpty()) {
                Text(
                    text = song.album,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
