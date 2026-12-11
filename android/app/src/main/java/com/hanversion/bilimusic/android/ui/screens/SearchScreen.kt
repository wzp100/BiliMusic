package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hanversion.bilimusic.android.core.formatCount
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.UpUserItem
import com.hanversion.bilimusic.android.model.SearchItem
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.components.EmptyBox
import com.hanversion.bilimusic.android.ui.components.ErrorBox
import com.hanversion.bilimusic.android.ui.components.LoadMoreFooter
import com.hanversion.bilimusic.android.ui.components.LoadingBox
import com.hanversion.bilimusic.android.ui.components.TrackRow
import com.hanversion.bilimusic.android.ui.navigation.SearchType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val api: BiliApi,
    private val player: PlayerController,
) : ViewModel() {

    data class UiState(
        val query: String = "",
        val type: SearchType = SearchType.VIDEO,
        val videos: List<SearchItem> = emptyList(),
        val users: List<UpUserItem> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
        val page: Int = 1,
        val totalPages: Int = 1,
        val loadingMore: Boolean = false,
        val submitted: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val playerState: StateFlow<PlayerState> = player.state

    fun setQuery(value: String) {
        _state.update { it.copy(query = value) }
    }

    fun setType(type: SearchType) {
        if (_state.value.type == type) return
        _state.update { it.copy(type = type, videos = emptyList(), users = emptyList(), page = 1) }
        if (_state.value.submitted) search()
    }

    fun search() {
        val keyword = _state.value.query.trim()
        if (keyword.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, submitted = true, page = 1) }
            try {
                loadPage(1, reset = true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(loading = false, loadingMore = false, error = error.userMessage()) }
            }
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.loading || current.loadingMore || current.page >= current.totalPages) return
        viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            try {
                loadPage(current.page + 1, reset = false)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(loadingMore = false) }
            }
        }
    }

    private suspend fun loadPage(page: Int, reset: Boolean) {
        val current = _state.value
        val keyword = current.query.trim()
        when (current.type) {
            SearchType.VIDEO -> {
                val result = api.searchVideo(keyword, page)
                val known = if (reset) HashSet() else current.videos.mapTo(HashSet()) { it.bvid }
                val fresh = result.items.filter { known.add(it.bvid) }
                _state.update {
                    it.copy(
                        videos = if (reset) fresh else it.videos + fresh,
                        page = page,
                        totalPages = result.totalPages,
                        loading = false,
                        loadingMore = false,
                        error = null,
                    )
                }
            }
            SearchType.USER -> {
                val result = api.searchUser(keyword, page)
                val known = if (reset) HashSet() else current.users.mapTo(HashSet()) { it.mid }
                val fresh = result.items.filter { known.add(it.mid) }
                _state.update {
                    it.copy(
                        users = if (reset) fresh else it.users + fresh,
                        page = page,
                        totalPages = result.totalPages,
                        loading = false,
                        loadingMore = false,
                        error = null,
                    )
                }
            }
        }
    }

    fun play(track: Track) = player.play(track)
}

/** 搜索：视频与 UP 主两种结果，支持滚动加载。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    initialQuery: String,
    initialType: SearchType,
    onBack: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    onOpenUser: (Long, String) -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(initialQuery, initialType) {
        viewModel.setType(initialType)
        if (initialQuery.isNotEmpty()) {
            viewModel.setQuery(initialQuery)
            viewModel.search()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("搜索") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("搜索音乐、视频或 UP 主") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { viewModel.setQuery("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除")
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        keyboard?.hide()
                        viewModel.search()
                    },
                ),
            )
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchType.entries.forEach { type ->
                    FilterChip(
                        selected = state.type == type,
                        onClick = { viewModel.setType(type) },
                        label = { Text(type.label) },
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
            }

            when {
                state.loading -> LoadingBox()
                state.error != null && state.videos.isEmpty() && state.users.isEmpty() ->
                    ErrorBox(state.error.orEmpty(), viewModel::search)
                !state.submitted -> EmptyBox("输入关键词开始搜索")
                state.type == SearchType.VIDEO && state.videos.isEmpty() -> EmptyBox("没有找到相关视频")
                state.type == SearchType.USER && state.users.isEmpty() -> EmptyBox("没有找到相关 UP 主")
                state.type == SearchType.VIDEO -> LazyColumn {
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
                            hasMore = state.page < state.totalPages,
                            onLoadMore = viewModel::loadMore,
                        )
                    }
                }
                else -> LazyColumn {
                    items(state.users, key = { it.mid }) { user ->
                        UpUserRow(user = user, onClick = { onOpenUser(user.mid, user.name) })
                    }
                    item {
                        LoadMoreFooter(
                            loading = state.loadingMore,
                            hasMore = state.page < state.totalPages,
                            onLoadMore = viewModel::loadMore,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpUserRow(user: UpUserItem, onClick: () -> Unit) {
    ListItem(
        headlineContent = {
            Text(user.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            Text(
                text = "${formatCount(user.fans)}粉丝 · ${user.videos}个视频",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingContent = {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(user.avatar).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape),
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    )
}
