package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.formatCount
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.model.DynamicVideo
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.ui.components.EmptyBox
import com.hanversion.bilimusic.android.ui.components.ErrorBox
import com.hanversion.bilimusic.android.ui.components.HeroTone
import com.hanversion.bilimusic.android.ui.components.MusicHero
import com.hanversion.bilimusic.android.ui.components.SectionHeader
import com.hanversion.bilimusic.android.ui.components.LoadMoreFooter
import com.hanversion.bilimusic.android.ui.components.LoadingBox
import com.hanversion.bilimusic.android.ui.components.TrackRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    val playback = player.trackPlayback
    private var request: Job? = null

    init {
        viewModelScope.launch {
            auth.state.collect { account ->
                request?.cancel()
                val ready = account.isLoggedIn && !account.loading && !account.checkFailed
                _state.value = UiState(loading = account.loading || ready, needsLogin = !account.isLoggedIn)
                if (ready) refresh()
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
@Composable
fun PodcastsScreen(
    onTrackMenu: (Track) -> Unit,
    onOpenUser: (Long, String) -> Unit,
    onOpenLogin: () -> Unit,
    viewModel: PodcastsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val account by viewModel.account.collectAsStateWithLifecycle()
    val playback by viewModel.playback.collectAsStateWithLifecycle()

    LazyColumn {
        item {
            MusicHero(
                eyebrow = "Following",
                title = "播客",
                subtitle = if (state.needsLogin) "登录后收听关注 UP 主的最新动态。" else "关注 UP 主的最新视频动态。",
                image = state.videos.firstOrNull()?.coverUrl,
                tone = HeroTone.Purple,
                action = if (state.needsLogin) "登录" else "播放动态",
                actionIcon = if (state.needsLogin) Icons.Rounded.AccountCircle else Icons.Rounded.PlayArrow,
                onAction = when {
                    state.loading || account.checkFailed -> null
                    state.needsLogin -> onOpenLogin
                    state.videos.isNotEmpty() -> viewModel::playAll
                    else -> null
                },
            )
        }
        when {
            state.loading -> item { LoadingBox(Modifier.height(160.dp)) }
            account.checkFailed -> item { ErrorBox("暂时无法确认登录状态", viewModel::refresh) }
            state.needsLogin -> Unit
            state.error != null && state.videos.isEmpty() ->
                item { ErrorBox(state.error.orEmpty(), viewModel::refresh) }
            else -> {
                item {
                    SectionHeader(
                        "关注动态",
                        icon = Icons.Rounded.Podcasts,
                        actionLabel = "刷新",
                        onAction = viewModel::refresh,
                    )
                }
                if (state.videos.isEmpty()) item { EmptyBox("还没有关注动态") }
                items(state.videos, key = { it.id }) { video ->
                    val track = video.toTrack()
                    TrackRow(
                        track = track,
                        onClick = { viewModel.play(track) },
                        onMenu = { onTrackMenu(track) },
                        playback = playback,
                        subtitle = "${video.author} · ${formatCount(video.playCount)}次播放",
                        trailing = if (video.authorMid <= 0) null else ({
                            IconButton(onClick = { onOpenUser(video.authorMid, video.author) }) {
                                Icon(Icons.Rounded.Person, "查看 UP 主", Modifier.size(20.dp))
                            }
                        }),
                    )
                }
                if (state.videos.isNotEmpty()) item {
                    LoadMoreFooter(state.loadingMore, state.hasMore, viewModel::loadMore)
                }
            }
        }
    }
}
