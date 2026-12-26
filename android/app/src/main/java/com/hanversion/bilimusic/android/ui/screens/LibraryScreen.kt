package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.formatTimecode
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.DownloadManager
import com.hanversion.bilimusic.android.data.DownloadState
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.model.FavoriteFolder
import com.hanversion.bilimusic.android.model.HistoryCursor
import com.hanversion.bilimusic.android.model.Playlist
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.components.Artwork
import com.hanversion.bilimusic.android.ui.components.EmptyBox
import com.hanversion.bilimusic.android.ui.components.ErrorBox
import com.hanversion.bilimusic.android.ui.components.LoadMoreFooter
import com.hanversion.bilimusic.android.ui.components.LoadingBox
import com.hanversion.bilimusic.android.ui.components.SectionHeader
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

private enum class LibraryTab(val title: String) {
    RECENT("最近"),
    FAVORITES("喜欢"),
    PLAYLISTS("歌单"),
    HISTORY("历史"),
    DOWNLOADS("下载"),
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val library: LibraryStore,
    private val api: BiliApi,
    private val auth: AuthRepository,
    private val player: PlayerController,
    private val downloads: DownloadManager,
) : ViewModel() {

    data class HistoryState(
        val tracks: List<Track> = emptyList(),
        val loading: Boolean = false,
        val error: String? = null,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = false,
        val cursor: HistoryCursor = HistoryCursor(),
    )

    val recent: StateFlow<List<Track>> = library.recent
    val favorites: StateFlow<List<Track>> = library.favorites
    val playlists: StateFlow<List<Playlist>> = library.playlists
    val playerState: StateFlow<PlayerState> = player.state
    val authState = auth.state

    val downloadItems = downloads.items
    val downloadStates = downloads.states
    val pendingTracks = downloads.pendingTracks

    private val _history = MutableStateFlow(HistoryState())
    val history: StateFlow<HistoryState> = _history.asStateFlow()

    private val _folders = MutableStateFlow<List<FavoriteFolder>>(emptyList())
    val folders: StateFlow<List<FavoriteFolder>> = _folders.asStateFlow()

    private val _foldersLoading = MutableStateFlow(false)
    val foldersLoading: StateFlow<Boolean> = _foldersLoading.asStateFlow()

    private var historyRequested = false
    private var foldersRequested = false
    private var historyJob: Job? = null
    private var foldersJob: Job? = null

    init {
        viewModelScope.launch {
            var previous = auth.state.value.mid
            auth.state.collect { account ->
                if (account.mid != previous) {
                    previous = account.mid
                    historyJob?.cancel()
                    foldersJob?.cancel()
                    historyRequested = false
                    foldersRequested = false
                    _history.value = HistoryState()
                    _folders.value = emptyList()
                    _foldersLoading.value = false
                }
            }
        }
    }

    fun loadHistory(force: Boolean = false) {
        if (!auth.state.value.isLoggedIn || (historyRequested && !force)) return
        historyRequested = true
        historyJob?.cancel()
        historyJob = viewModelScope.launch {
            _history.update { it.copy(loading = true, error = null) }
            try {
                val page = api.history(HistoryCursor())
                _history.value = HistoryState(
                    tracks = page.tracks,
                    cursor = page.cursor,
                    hasMore = page.hasMore,
                )
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _history.update { it.copy(loading = false, error = error.userMessage()) }
            }
        }
    }

    fun loadMoreHistory() {
        val current = _history.value
        if (current.loading || current.loadingMore || !current.hasMore) return
        historyJob = viewModelScope.launch {
            _history.update { it.copy(loadingMore = true) }
            try {
                val page = api.history(current.cursor)
                val known = current.tracks.mapTo(HashSet()) { it.id }
                val fresh = page.tracks.filter { known.add(it.id) }
                _history.update {
                    it.copy(
                        tracks = it.tracks + fresh,
                        cursor = page.cursor,
                        hasMore = page.hasMore && fresh.isNotEmpty(),
                        loadingMore = false,
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _history.update { it.copy(loadingMore = false, hasMore = false) }
            }
        }
    }

    fun loadFolders(force: Boolean = false) {
        if (foldersRequested && !force) return
        val mid = auth.state.value.mid
        if (mid <= 0) {
            _folders.value = emptyList()
            return
        }
        foldersRequested = true
        foldersJob?.cancel()
        foldersJob = viewModelScope.launch {
            _foldersLoading.value = true
            _folders.value = try {
                api.folders(mid)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                emptyList()
            }
            _foldersLoading.value = false
        }
    }

    fun refresh() {
        if (auth.state.value.checkFailed) {
            viewModelScope.launch { auth.refresh() }
            return
        }
        loadFolders(force = true)
        if (auth.state.value.isLoggedIn) loadHistory(force = true)
    }

    fun createPlaylist(name: String, description: String = "") {
        library.createPlaylist(name, description)
    }

    fun play(track: Track) = player.play(track)

    fun playAll(tracks: List<Track>) = player.playAll(tracks)

    fun removeFavorite(id: String) = library.removeFavorite(id)

    fun retryDownload(track: Track) = downloads.retry(track)

    fun cancelDownload(track: Track) = downloads.cancel(track)

    fun removeDownload(track: Track) = downloads.remove(track)

    fun clearDownloads() = downloads.removeAll()

    fun downloadTotalBytes(): Long = downloads.totalBytes
}

/** 资料库：最近 / 喜欢 / 歌单 / 历史 / 下载。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    onTrackMenu: (Track) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenFavorite: (Long, String) -> Unit,
    onOpenLogin: () -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val foldersLoading by viewModel.foldersLoading.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val downloadItems by viewModel.downloadItems.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val pendingTracks by viewModel.pendingTracks.collectAsStateWithLifecycle()

    var tabIndex by remember { mutableIntStateOf(0) }
    var showCreate by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newDescription by remember { mutableStateOf("") }
    val tab = LibraryTab.entries[tabIndex]

    LaunchedEffect(tab, authState.mid) {
        when (tab) {
            LibraryTab.HISTORY -> if (authState.isLoggedIn) viewModel.loadHistory()
            LibraryTab.PLAYLISTS -> if (authState.isLoggedIn) viewModel.loadFolders()
            else -> Unit
        }
    }

    if (showCreate) {
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("新建歌单") },
            text = {
                Column {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("歌单名") },
                        singleLine = true,
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        value = newDescription,
                        onValueChange = { newDescription = it },
                        label = { Text("描述（可选）") },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        viewModel.createPlaylist(newName.trim(), newDescription.trim())
                        newName = ""
                        newDescription = ""
                        showCreate = false
                    },
                ) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("取消") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("资料库") },
                actions = {
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                    }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            TabRow(selectedTabIndex = tabIndex) {
                LibraryTab.entries.forEachIndexed { index, item ->
                    Tab(
                        selected = tabIndex == index,
                        onClick = { tabIndex = index },
                        text = { Text(item.title) },
                    )
                }
            }

            when (tab) {
                LibraryTab.RECENT -> TrackList(
                    tracks = recent,
                    playerState = playerState,
                    emptyMessage = "还没有播放记录",
                    onPlay = viewModel::play,
                    onMenu = onTrackMenu,
                    onPlayAll = { viewModel.playAll(recent) },
                )
                LibraryTab.FAVORITES -> TrackList(
                    tracks = favorites,
                    playerState = playerState,
                    emptyMessage = "还没有喜欢的歌曲",
                    onPlay = viewModel::play,
                    onMenu = onTrackMenu,
                    onPlayAll = { viewModel.playAll(favorites) },
                )
                LibraryTab.PLAYLISTS -> LazyColumn {
                    item {
                        SectionHeader(
                            title = "本地歌单",
                            actionLabel = "新建",
                            onAction = { showCreate = true },
                        )
                    }
                    if (playlists.isEmpty()) {
                        item {
                            Text(
                                text = "还没有本地歌单",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                    items(playlists, key = { it.id }) { playlist ->
                        ListItem(
                            headlineContent = {
                                Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = { Text("${playlist.tracks.size} 首") },
                            leadingContent = {
                                Artwork(
                                    url = playlist.coverUrl.ifEmpty { playlist.tracks.firstOrNull()?.coverUrl },
                                    size = 48.dp,
                                )
                            },
                            modifier = Modifier.clickable { onOpenPlaylist(playlist.id) },
                        )
                    }
                    item { SectionHeader(title = "B 站收藏夹") }
                    if (authState.loading) {
                        item { LoadingBox(Modifier.padding(32.dp)) }
                    } else if (authState.checkFailed) {
                        item { ErrorBox("暂时无法确认登录状态", viewModel::refresh) }
                    } else if (!authState.isLoggedIn) {
                        item {
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(
                                    text = "登录后可以查看并播放 B 站云收藏夹",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(8.dp))
                                Button(onClick = onOpenLogin, modifier = Modifier.padding(top = 8.dp)) {
                                    Text("登录")
                                }
                            }
                        }
                    } else if (foldersLoading) {
                        item { LoadingBox(Modifier.padding(32.dp)) }
                    } else if (folders.isEmpty()) {
                        item {
                            Text(
                                text = "没有找到收藏夹",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    } else {
                        items(folders, key = { it.id }) { folder ->
                            ListItem(
                                headlineContent = {
                                    Text(folder.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = { Text("${folder.mediaCount} 个内容") },
                                leadingContent = {
                                    Artwork(url = folder.coverUrl, size = 48.dp)
                                },
                                modifier = Modifier.clickable { onOpenFavorite(folder.id, folder.title) },
                            )
                        }
                    }
                }
                LibraryTab.HISTORY -> when {
                    authState.loading -> LoadingBox()
                    authState.checkFailed -> ErrorBox("暂时无法确认登录状态", viewModel::refresh)
                    !authState.isLoggedIn -> EmptyBox(
                        message = "登录后可以查看 B 站官方历史记录",
                        actionLabel = "登录",
                        onAction = onOpenLogin,
                    )
                    history.loading -> LoadingBox()
                    history.error != null && history.tracks.isEmpty() ->
                        ErrorBox(history.error.orEmpty(), { viewModel.loadHistory(force = true) })
                    history.tracks.isEmpty() -> EmptyBox("还没有历史记录")
                    else -> LazyColumn {
                        items(history.tracks, key = { it.id }) { track ->
                            TrackRow(
                                track = track,
                                onClick = { viewModel.play(track) },
                                onMenu = { onTrackMenu(track) },
                                isPlaying = playerState.currentTrack?.id == track.id,
                            )
                        }
                        item {
                            LoadMoreFooter(
                                loading = history.loadingMore,
                                hasMore = history.hasMore,
                                onLoadMore = viewModel::loadMoreHistory,
                            )
                        }
                    }
                }
                LibraryTab.DOWNLOADS -> LazyColumn {
                    if (pendingTracks.isNotEmpty()) {
                        item { SectionHeader(title = "正在下载") }
                        items(pendingTracks.values.toList(), key = { "pending-${it.id}" }) { track ->
                            val state = downloadStates[track.id]
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    when (state) {
                                        is DownloadState.Failed -> IconButton(onClick = { viewModel.retryDownload(track) }) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = "重试")
                                        }
                                        else -> IconButton(onClick = { viewModel.cancelDownload(track) }) {
                                            Icon(Icons.Rounded.Close, contentDescription = "取消")
                                        }
                                    }
                                }
                                when (state) {
                                    is DownloadState.Downloading -> LinearProgressIndicator(
                                        progress = { state.progress },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    is DownloadState.Failed -> Text(
                                        text = state.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    else -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                    item {
                        SectionHeader(
                            title = "本地下载",
                            subtitle = if (downloadItems.isEmpty()) {
                                null
                            } else {
                                "${downloadItems.size} 首 · ${viewModel.downloadTotalBytes() / 1024 / 1024} MB"
                            },
                            actionLabel = if (downloadItems.isEmpty()) null else "清空",
                            onAction = viewModel::clearDownloads,
                        )
                    }
                    if (downloadItems.isEmpty()) {
                        item {
                            Text(
                                text = "还没有离线下载的歌曲",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                    items(downloadItems, key = { it.id }) { item ->
                        TrackRow(
                            track = item.track,
                            onClick = { viewModel.play(item.track) },
                            onMenu = { onTrackMenu(item.track) },
                            isPlaying = playerState.currentTrack?.id == item.track.id,
                            subtitle = "${item.track.artist} · ${formatTimecode(item.track.duration)}",
                            trailing = {
                                IconButton(onClick = { viewModel.removeDownload(item.track) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "删除下载")
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackList(
    tracks: List<Track>,
    playerState: PlayerState,
    emptyMessage: String,
    onPlay: (Track) -> Unit,
    onMenu: (Track) -> Unit,
    onPlayAll: () -> Unit,
) {
    if (tracks.isEmpty()) {
        EmptyBox(emptyMessage)
        return
    }
    LazyColumn {
        item {
            SectionHeader(
                title = "${tracks.size} 首",
                actionLabel = "播放全部",
                onAction = onPlayAll,
            )
        }
        items(tracks, key = { it.id }) { track ->
            TrackRow(
                track = track,
                onClick = { onPlay(track) },
                onMenu = { onMenu(track) },
                isPlaying = playerState.currentTrack?.id == track.id,
            )
        }
    }
}
