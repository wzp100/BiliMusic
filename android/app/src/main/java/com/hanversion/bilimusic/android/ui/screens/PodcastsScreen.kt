package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.model.DynamicVideo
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PodcastsViewModel @Inject constructor(
    private val api: BiliApi,
    private val auth: AuthRepository,
    private val player: PlayerController,
) : ViewModel() {

    data class UiState(
        val videos: List<DynamicVideo> = emptyList(),
        val loading: Boolean = true,
        val error: String? = null,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = true,
        val offset: String = "",
        val needsLogin: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val playerState: StateFlow<PlayerState> = player.state
    private var request: Job? = null

    init {
        viewModelScope.launch {
            auth.state.map { it.mid to it.loading }.distinctUntilChanged().collect { (mid, loading) ->
                request?.cancel()
                _state.value = UiState(loading = loading || mid > 0, needsLogin = !loading && mid == 0L)
                if (!loading && mid > 0) refresh()
            }
        }
    }

    fun refresh() {
        request?.cancel()
        if (auth.state.value.checkFailed) {
            viewModelScope.launch { auth.refresh() }
            return
        }
        request = viewModelScope.launch {
            _state.update { it.copy(loading = true, loadingMore = false, error = null) }
            if (!auth.state.value.isLoggedIn) {
                _state.update { it.copy(loading = false, needsLogin = true, videos = emptyList()) }
                return@launch
            }
            try {
                val page = api.followingVideos(offset = "")
                _state.update {
                    it.copy(
                        videos = page.videos,
                        offset = page.offset,
                        hasMore = page.hasMore,
                        loading = false,
                        needsLogin = false,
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
        if (!auth.state.value.isLoggedIn || current.loadingMore || !current.hasMore || current.loading) return
        request = viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            try {
                val page = api.followingVideos(offset = current.offset)
                val known = _state.value.videos.mapTo(HashSet()) { it.id }
                val fresh = page.videos.filter { known.add(it.id) }
                _state.update {
                    it.copy(
                        videos = it.videos + fresh,
                        offset = page.offset,
                        hasMore = page.hasMore && fresh.isNotEmpty(),
                        loadingMore = false,
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(loadingMore = false, hasMore = false) }
            }
        }
    }

    fun play(track: Track) = player.play(track)

    val account = auth.state

    fun playAll() = player.playAll(_state.value.videos.map { it.toTrack() })
}

/** 播客：关注 UP 主的最新视频动态。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastsScreen(
    onTrackMenu: (Track) -> Unit,
    onOpenUser: (Long, String) -> Unit,
    onOpenLogin: () -> Unit,
    viewModel: PodcastsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val account by viewModel.account.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("播客") },
                actions = {
                    androidx.compose.material3.TextButton(onClick = viewModel::refresh) { Text("刷新") }
                },
            )
        },
    ) { padding ->
        when {
            state.loading -> LoadingBox(Modifier.padding(padding))
            account.checkFailed -> ErrorBox("暂时无法确认登录状态", viewModel::refresh, Modifier.padding(padding))
            state.needsLogin -> EmptyBox(
                message = "登录后可以查看关注 UP 主的最新动态",
                modifier = Modifier.padding(padding),
                actionLabel = "登录",
                onAction = onOpenLogin,
            )
            state.error != null && state.videos.isEmpty() ->
                ErrorBox(state.error.orEmpty(), viewModel::refresh, Modifier.padding(padding))
            state.videos.isEmpty() -> EmptyBox("还没有关注动态", Modifier.padding(padding))
            else -> LazyColumn(modifier = Modifier.padding(padding)) {
                items(state.videos, key = { it.id }) { video ->
                    val track = video.toTrack()
                    TrackRow(
                        track = track,
                        onClick = { viewModel.play(track) },
                        onMenu = { onTrackMenu(track) },
                        isPlaying = playerState.currentTrack?.id == track.id,
                        subtitle = "${video.author} · ${com.hanversion.bilimusic.android.core.formatCount(video.playCount)}次播放",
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
