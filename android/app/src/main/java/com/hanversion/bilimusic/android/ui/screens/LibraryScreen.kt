package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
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
import com.hanversion.bilimusic.android.ui.components.Artwork
import com.hanversion.bilimusic.android.ui.components.ConfirmClearDialog
import com.hanversion.bilimusic.android.ui.components.HeroTone
import com.hanversion.bilimusic.android.ui.components.MusicHero
import com.hanversion.bilimusic.android.ui.components.PageHeading
import com.hanversion.bilimusic.android.ui.components.SegmentedPicker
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
    val playback = player.trackPlayback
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

    fun toggleLike(track: Track) = player.toggleLike(track)

    fun clearRecent() = library.saveRecentTracks(emptyList())

    fun retryDownload(track: Track) = downloads.retry(track)

    fun cancelDownload(track: Track) = downloads.cancel(track)

    fun removeDownload(track: Track) = downloads.remove(track)

    fun clearDownloads() = downloads.removeAll()

    fun downloadTotalBytes(): Long = downloads.totalBytes
}

/** 资料库：最近 / 喜欢 / 歌单 / 历史 / 下载。 */
@Composable
fun LibraryScreen(
    onTrackMenu: (Track) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenFavorite: (Long, String) -> Unit,
    onOpenLogin: () -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val foldersLoading by viewModel.foldersLoading.collectAsStateWithLifecycle()
    val playback by viewModel.playback.collectAsStateWithLifecycle()
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val downloadItems by viewModel.downloadItems.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val pendingTracks by viewModel.pendingTracks.collectAsStateWithLifecycle()

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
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
                    Spacer(Modifier.height(8.dp))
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

    if (confirmClear) {
        val recentTab = tab == LibraryTab.RECENT
        ConfirmClearDialog(
            title = if (recentTab) "清空最近播放？" else "清空本地下载？",
            message = if (recentTab) "只清空本机的播放记录。" else "将移除所有已下载的音频文件。",
            onConfirm = if (recentTab) viewModel::clearRecent else viewModel::clearDownloads,
            onDismiss = { confirmClear = false },
        )
    }

    Column {
        PageHeading("资料库") {
            if (tab == LibraryTab.HISTORY || tab == LibraryTab.PLAYLISTS) {
                IconButton(onClick = viewModel::refresh) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                }
            }
            IconButton(onClick = if (authState.isLoggedIn) onOpenSettings else onOpenLogin) {
                if (authState.isLoggedIn && authState.avatar.isNotEmpty()) {
                    Artwork(authState.avatar, 30.dp, cornerRadius = 15.dp)
                } else {
                    Icon(Icons.Rounded.AccountCircle, "账号", modifier = Modifier.size(29.dp))
                }
            }
        }
        SegmentedPicker(LibraryTab.entries.map { it.title }, tabIndex) { tabIndex = it }

        when (tab) {
            LibraryTab.RECENT, LibraryTab.FAVORITES, LibraryTab.HISTORY -> {
                val tracks = when (tab) {
                    LibraryTab.RECENT -> recent
                    LibraryTab.FAVORITES -> favorites
                    else -> history.tracks
                }
                val isHistory = tab == LibraryTab.HISTORY
                val isRecent = tab == LibraryTab.RECENT
                val historyReady = authState.isLoggedIn && !authState.loading && !authState.checkFailed
                LazyColumn {
                    item {
                        MusicHero(
                            eyebrow = if (isHistory) "Bilibili History" else if (isRecent) "Recently Played" else "Favorites",
                            title = if (isHistory) "历史记录" else if (isRecent) "最近播放" else "我喜欢",
                            tone = if (isHistory) HeroTone.Purple else if (isRecent) HeroTone.Blue else HeroTone.Red,
                            subtitle = when {
                                isHistory && !historyReady -> "登录后即可查看 B 站历史记录。"
                                isHistory -> "最近在 B 站看过的 ${tracks.size} 个视频。"
                                tracks.isEmpty() && isRecent -> "播放过的音乐会出现在这里。"
                                tracks.isEmpty() -> "轻点爱心，把喜欢的音乐留在这里。"
                                isRecent -> "继续听最近播放的 ${tracks.size} 首音乐。"
                                else -> "已收藏 ${tracks.size} 首音乐。"
                            },
                            image = tracks.firstOrNull()?.coverUrl,
                            action = if (isHistory && !historyReady) null else "播放全部",
                            onAction = if (tracks.isEmpty()) null else ({ viewModel.playAll(tracks) }),
                            secondaryAction = {
                                if (isRecent && tracks.isNotEmpty()) {
                                    TextButton(onClick = { confirmClear = true }) {
                                        Icon(Icons.Rounded.Delete, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                        Text("清空", color = Color.White)
                                    }
                                }
                            },
                        )
                    }
                    when {
                        isHistory && (authState.loading || history.loading) -> item { LoadingBox(Modifier.height(120.dp)) }
                        isHistory && authState.checkFailed -> item { ErrorBox("暂时无法确认登录状态", viewModel::refresh) }
                        isHistory && !authState.isLoggedIn -> item {
                            EmptyBox("登录后可以查看 B 站官方历史记录", actionLabel = "登录", onAction = onOpenLogin)
                        }
                        isHistory && history.error != null && tracks.isEmpty() -> item {
                            ErrorBox(history.error.orEmpty(), { viewModel.loadHistory(force = true) })
                        }
                        tracks.isEmpty() -> item {
                            EmptyBox(if (isHistory) "还没有历史记录" else if (isRecent) "还没有播放记录" else "还没有喜欢的歌曲")
                        }
                        else -> {
                            item {
                                SectionHeader(
                                    if (isHistory) "最近观看" else if (isRecent) "播放记录" else "收藏曲目",
                                    icon = if (isHistory || isRecent) Icons.Rounded.History else Icons.Rounded.Favorite,
                                )
                            }
                            itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                                TrackRow(
                                    track,
                                    onClick = { viewModel.play(track) },
                                    onMenu = { onTrackMenu(track) },
                                    index = index + 1,
                                    playback = playback,
                                    favorite = favorites.any { it.id == track.id },
                                    onToggleFavorite = { viewModel.toggleLike(track) },
                                )
                            }
                            if (isHistory) item {
                                LoadMoreFooter(history.loadingMore, history.hasMore, viewModel::loadMoreHistory)
                            }
                        }
                    }
                }
            }
            LibraryTab.PLAYLISTS -> LazyColumn {
                item {
                    MusicHero(
                        eyebrow = "Your Library",
                        title = "所有歌单",
                        subtitle = "${playlists.size} 个本地歌单，登录后可查看 B 站收藏夹。",
                        tone = HeroTone.Pink,
                        image = playlists.firstOrNull()?.tracks?.firstOrNull()?.coverUrl,
                        action = "新建歌单",
                        actionIcon = Icons.Rounded.Add,
                        onAction = { showCreate = true },
                    )
                    SectionHeader("本地歌单", icon = Icons.Rounded.LibraryMusic)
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
                items(playlists, key = { "playlist:${it.id}" }) { playlist ->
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
                item { SectionHeader(title = "B 站收藏夹", icon = Icons.Rounded.Cloud) }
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
                            Spacer(Modifier.height(8.dp))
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
            LibraryTab.DOWNLOADS -> LazyColumn {
                item {
                    MusicHero(
                        eyebrow = "Downloads",
                        title = "本地下载",
                        subtitle = "${downloadItems.size} 首 · ${viewModel.downloadTotalBytes() / 1024 / 1024} MB",
                        tone = HeroTone.Blue,
                        image = downloadItems.firstOrNull()?.track?.coverUrl,
                        action = "播放全部",
                        onAction = if (downloadItems.isEmpty()) null else ({ viewModel.playAll(downloadItems.map { it.track }) }),
                    )
                }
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
                if (downloadItems.isNotEmpty()) {
                    item {
                        SectionHeader(
                            title = "下载列表",
                            icon = Icons.Rounded.Download,
                            actionLabel = "清空",
                            onAction = { confirmClear = true },
                        )
                    }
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
                        playback = playback,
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
