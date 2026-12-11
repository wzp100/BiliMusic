package com.hanversion.bilimusic.android.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.model.Playlist
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.components.EmptyBox
import com.hanversion.bilimusic.android.ui.components.TrackRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class PlaylistDetailViewModel @Inject constructor(
    private val library: LibraryStore,
    private val player: PlayerController,
) : ViewModel() {

    private val playlistId = MutableStateFlow("")

    val playlist: StateFlow<Playlist?> = combine(library.playlists, playlistId) { list, id ->
        list.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val playerState: StateFlow<PlayerState> = player.state

    fun start(id: String) {
        playlistId.value = id
    }

    fun play(track: Track) = player.play(track)

    fun playAll() {
        playlist.value?.tracks?.takeIf { it.isNotEmpty() }?.let(player::playAll)
    }

    fun playNext(track: Track) = player.playNext(track)

    fun addToQueue(track: Track) = player.addToQueue(track)

    fun removeTracks(ids: List<String>) {
        val id = playlistId.value
        if (id.isNotEmpty()) library.removeTracks(ids, id)
    }

    fun deletePlaylist() {
        val id = playlistId.value
        if (id.isNotEmpty()) library.deletePlaylist(id)
    }
}

/** 本地歌单详情：播放全部、批量移出、删除歌单。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlistId: String,
    onBack: () -> Unit,
    onTrackMenu: (Track) -> Unit,
    viewModel: PlaylistDetailViewModel = hiltViewModel(),
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }

    LaunchedEffect(playlistId) { viewModel.start(playlistId) }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除歌单") },
            text = { Text("删除后无法恢复，确定删除「${playlist?.name.orEmpty()}」吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        viewModel.deletePlaylist()
                        onBack()
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(playlist?.name ?: "歌单") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (editing) {
                        TextButton(
                            enabled = selected.isNotEmpty(),
                            onClick = {
                                viewModel.removeTracks(selected.toList())
                                selected.clear()
                                editing = false
                            },
                        ) { Text("移出 ${selected.size}") }
                        IconButton(onClick = { editing = false; selected.clear() }) {
                            Icon(Icons.Rounded.Close, contentDescription = "退出编辑")
                        }
                    } else {
                        IconButton(onClick = viewModel::playAll) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "播放全部")
                        }
                        IconButton(onClick = { editing = true }) {
                            Icon(Icons.Rounded.Edit, contentDescription = "编辑")
                        }
                        IconButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "删除歌单")
                        }
                    }
                },
            )
        },
    ) { padding ->
        val tracks = playlist?.tracks.orEmpty()
        when {
            playlist == null -> EmptyBox("歌单不存在或已删除", Modifier.padding(padding))
            tracks.isEmpty() -> EmptyBox("这个歌单还没有歌曲", Modifier.padding(padding))
            else -> LazyColumn(modifier = Modifier.padding(padding)) {
                items(tracks, key = { it.id }) { track ->
                    TrackRow(
                        track = track,
                        onClick = {
                            if (editing) {
                                if (track.id in selected) selected.remove(track.id) else selected.add(track.id)
                            } else {
                                viewModel.play(track)
                            }
                        },
                        onMenu = if (editing) null else ({ onTrackMenu(track) }),
                        isPlaying = playerState.currentTrack?.id == track.id,
                        trailing = if (editing) {
                            {
                                Checkbox(
                                    checked = track.id in selected,
                                    onCheckedChange = {
                                        if (it) selected.add(track.id) else selected.remove(track.id)
                                    },
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}
