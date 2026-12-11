package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.model.FavoriteFolder
import com.hanversion.bilimusic.android.model.SearchItem
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.components.EmptyBox
import com.hanversion.bilimusic.android.ui.components.ErrorBox
import com.hanversion.bilimusic.android.ui.components.LoadMoreFooter
import com.hanversion.bilimusic.android.ui.components.LoadingBox
import com.hanversion.bilimusic.android.ui.components.TrackRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class UserSpaceViewModel @Inject constructor(
    private val api: BiliApi,
    private val player: PlayerController,
) : ViewModel() {

    data class UiState(
        val name: String = "",
        val videos: List<SearchItem> = emptyList(),
        val total: Long = 0,
        val loading: Boolean = true,
        val error: String? = null,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = true,
        val page: Int = 1,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val playerState: StateFlow<PlayerState> = player.state

    private var mid: Long = 0

    fun start(mid: Long, name: String) {
        if (this.mid == mid && _state.value.videos.isNotEmpty()) return
        this.mid = mid
        _state.value = UiState(name = name)
        load(1)
    }

    fun refresh() {
        _state.value = UiState(name = _state.value.name)
        load(1)
    }

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.loadingMore || !current.hasMore) return
        load(current.page + 1)
    }

    private fun load(page: Int) {
        viewModelScope.launch {
            _state.update { it.copy(loading = page == 1, loadingMore = page > 1, error = null) }
            try {
                val result = api.userVideos(mid, page)
                val known = if (page == 1) HashSet() else _state.value.videos.mapTo(HashSet()) { it.bvid }
                val fresh = result.items.filter { known.add(it.bvid) }
                _state.update {
                    val videos = if (page == 1) fresh else it.videos + fresh
                    it.copy(
                        videos = videos,
                        total = result.total,
                        page = page,
                        loading = false,
                        loadingMore = false,
                        hasMore = result.items.isNotEmpty() && videos.size < result.total,
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(loading = false, loadingMore = false, error = error.userMessage()) }
            }
        }
    }

    fun play(track: Track) = player.play(track)

    fun playAll() = player.playAll(_state.value.videos.map { it.toTrack() })
}

/** UP 主空间：像音乐人主页一样浏览投稿。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserSpaceScreen(
    mid: Long,
    name: String,
    onBack: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    viewModel: UserSpaceViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()

    LaunchedEffect(mid) { viewModel.start(mid, name) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.name.ifEmpty { "UP 主空间" }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::playAll) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "播放全部")
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.loading -> LoadingBox(Modifier.padding(padding))
            state.error != null && state.videos.isEmpty() ->
                ErrorBox(state.error.orEmpty(), viewModel::refresh, Modifier.padding(padding))
            state.videos.isEmpty() -> EmptyBox("这个 UP 主还没有投稿", Modifier.padding(padding))
            else -> LazyColumn(modifier = Modifier.padding(padding)) {
                items(state.videos, key = { it.bvid }) { item ->
                    val track = item.toTrack()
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

@HiltViewModel
class FavoriteFolderViewModel @Inject constructor(
    private val api: BiliApi,
    private val player: PlayerController,
) : ViewModel() {

    data class UiState(
        val title: String = "",
        val info: FavoriteFolder? = null,
        val tracks: List<Track> = emptyList(),
        val loading: Boolean = true,
        val error: String? = null,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = true,
        val page: Int = 1,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val playerState: StateFlow<PlayerState> = player.state

    private var mediaId: Long = 0

    fun start(mediaId: Long, title: String) {
        if (this.mediaId == mediaId && _state.value.tracks.isNotEmpty()) return
        this.mediaId = mediaId
        _state.value = UiState(title = title)
        load(1)
    }

    fun refresh() {
        _state.value = UiState(title = _state.value.title)
        load(1)
    }

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.loadingMore || !current.hasMore) return
        load(current.page + 1)
    }

    private fun load(page: Int) {
        viewModelScope.launch {
            _state.update { it.copy(loading = page == 1, loadingMore = page > 1, error = null) }
            try {
                val result = api.folderTracks(mediaId, page)
                val known = if (page == 1) HashSet() else _state.value.tracks.mapTo(HashSet()) { it.id }
                val fresh = result.tracks.filter { known.add(it.id) }
                _state.update {
                    it.copy(
                        info = result.info ?: it.info,
                        tracks = if (page == 1) fresh else it.tracks + fresh,
                        page = page,
                        loading = false,
                        loadingMore = false,
                        hasMore = result.hasMore && fresh.isNotEmpty(),
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(loading = false, loadingMore = false, error = error.userMessage()) }
            }
        }
    }

    fun play(track: Track) = player.play(track)

    fun playAll() = player.playAll(_state.value.tracks)
}

/** B 站云收藏夹详情。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoriteFolderScreen(
    mediaId: Long,
    title: String,
    onBack: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    viewModel: FavoriteFolderViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()

    LaunchedEffect(mediaId) { viewModel.start(mediaId, title) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.info?.title ?: state.title.ifEmpty { "收藏夹" }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::playAll) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "播放全部")
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.loading -> LoadingBox(Modifier.padding(padding))
            state.error != null && state.tracks.isEmpty() ->
                ErrorBox(state.error.orEmpty(), viewModel::refresh, Modifier.padding(padding))
            state.tracks.isEmpty() -> EmptyBox("这个收藏夹还没有内容", Modifier.padding(padding))
            else -> LazyColumn(modifier = Modifier.padding(padding)) {
                items(state.tracks, key = { it.id }) { track ->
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
