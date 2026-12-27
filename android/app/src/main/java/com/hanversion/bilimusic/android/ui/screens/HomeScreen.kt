package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FiberNew
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.formatTimecode
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.ui.components.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val api: BiliApi,
    private val player: PlayerController,
    library: LibraryStore,
) : ViewModel() {
    data class UiState(
        val ranking: List<Track> = emptyList(),
        val hotSongs: List<Track> = emptyList(),
        val newSongs: List<Track> = emptyList(),
        val channel: List<Track> = emptyList(),
        val loading: Boolean = true,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = false,
    ) {
        val featured get() = ranking.firstOrNull() ?: channel.firstOrNull() ?: hotSongs.firstOrNull() ?: newSongs.firstOrNull()
    }

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()
    val playback = player.trackPlayback
    val favorites = library.favorites
    private var page = 1

    init { refresh() }

    private suspend fun section(fetch: suspend () -> List<Track>): List<Track> = try {
        fetch().filter { it.id.isNotBlank() }.distinctBy { it.id }
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        emptyList()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val rank = async { section { api.musicRanking().map { it.toTrack() } } }
            val channel = async { section { api.musicChannel(1).map { it.toTrack() } } }
            val hot = async { section { api.comprehensiveRank().map { it.toTrack() } } }
            val fresh = async { section { api.newSongs().map { it.toTrack() } } }
            page = 1
            _state.value = UiState(
                ranking = rank.await(),
                channel = channel.await(),
                hotSongs = hot.await(),
                newSongs = fresh.await(),
                loading = false,
                hasMore = channel.await().isNotEmpty(),
            )
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.loadingMore || !current.hasMore || current.loading) return
        viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            val known = current.channel.mapTo(HashSet()) { it.id }
            val fresh = section { api.musicChannel(page + 1).map { it.toTrack() } }.filter { known.add(it.id) }
            if (fresh.isNotEmpty()) page++
            _state.update {
                it.copy(channel = it.channel + fresh, loadingMore = false, hasMore = fresh.isNotEmpty())
            }
        }
    }

    fun play(track: Track) = player.play(track)
    fun toggleLike(track: Track) = player.toggleLike(track)
    fun playChannel() = player.playAll(_state.value.channel)

    fun playAll() {
        val data = _state.value
        player.playAll((data.ranking + data.channel + data.hotSongs + data.newSongs).distinctBy { it.id }.take(24))
    }
}

@Composable
fun HomeScreen(
    onOpenSearch: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playback by viewModel.playback.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val current = playback.trackId

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("BiliMusic", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
            IconButton(onClick = onOpenSearch) {
                Icon(Icons.Rounded.Search, "搜索", modifier = Modifier.size(25.dp))
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(158.dp),
            contentPadding = PaddingValues(bottom = 18.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                MusicHero(
                    eyebrow = "B 站音乐区排行榜",
                    title = "发现新声音",
                    subtitle = "听听今天的热门投稿和新歌。",
                    image = state.featured?.coverUrl,
                    tone = HeroTone.Pink,
                    action = "播放全部",
                    onAction = if (state.featured == null) null else viewModel::playAll,
                )
            }
            if (state.loading) {
                item(span = { GridItemSpan(maxLineSpan) }) { LoadingBox(Modifier.height(140.dp)) }
            } else if (state.featured == null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    ErrorBox("暂时无法获取音乐内容，请检查网络后重试", viewModel::refresh)
                }
            }
            if (state.ranking.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    SectionHeader("热门排行榜", icon = Icons.AutoMirrored.Rounded.TrendingUp)
                }
                itemsIndexed(
                    if (expanded) state.ranking else state.ranking.take(10),
                    key = { _, track -> "rank:${track.id}" },
                    span = { _, _ -> GridItemSpan(maxLineSpan) },
                ) { index, track ->
                    TrackRow(
                        track,
                        index = index + 1,
                        playback = playback,
                        favorite = favorites.any { it.id == track.id },
                        onToggleFavorite = { viewModel.toggleLike(track) },
                        onClick = { viewModel.play(track) },
                        onMenu = { onTrackMenu(track) },
                    )
                }
                if (state.ranking.size > 10) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起排行榜" else "查看全部 ${state.ranking.size} 首")
                        }
                    }
                }
            }
            if (state.hotSongs.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    SongShelf("热歌榜", Icons.Rounded.LocalFireDepartment, state.hotSongs, current, viewModel::play, onTrackMenu)
                }
            }
            if (state.newSongs.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    SongShelf("新歌速递", Icons.Rounded.FiberNew, state.newSongs, current, viewModel::play, onTrackMenu)
                }
            }
            if (state.channel.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    SectionHeader(
                        "精选推荐",
                        icon = Icons.Rounded.AutoAwesome,
                        actionLabel = "播放全部",
                        onAction = viewModel::playChannel,
                    )
                }
                items(state.channel, key = { "channel:${it.id}" }) { track ->
                    FeaturedTrack(
                        track,
                        current == track.id,
                        { viewModel.play(track) },
                        { onTrackMenu(track) },
                        Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    )
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    LoadMoreFooter(state.loadingMore, state.hasMore, viewModel::loadMore)
                }
            }
        }
    }
}

@Composable
private fun SongShelf(
    title: String,
    icon: ImageVector,
    tracks: List<Track>,
    current: String?,
    onPlay: (Track) -> Unit,
    onMenu: (Track) -> Unit,
) {
    Column(Modifier.padding(bottom = 12.dp)) {
        SectionHeader(title, icon = icon)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(tracks, key = { it.id }) { track ->
                FeaturedTrack(track, current == track.id, { onPlay(track) }, { onMenu(track) }, Modifier.width(144.dp))
            }
        }
    }
}

@Composable
private fun FeaturedTrack(track: Track, current: Boolean, onPlay: () -> Unit, onMenu: () -> Unit, modifier: Modifier) {
    Column(modifier.combinedClickable(onClick = onPlay, onLongClick = onMenu, onLongClickLabel = "更多操作")) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            ArtworkFill(track.coverUrl, Modifier.fillMaxSize())
            if (track.duration > 0) {
                Text(
                    formatTimecode(track.duration),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
                    color = Color.White,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
        }
        Text(
            track.title.ifEmpty { "未命名歌曲" },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
            color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        Text(
            track.artist,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
