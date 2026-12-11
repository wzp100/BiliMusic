package com.hanversion.bilimusic.android.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hanversion.bilimusic.android.data.AuthState
import com.hanversion.bilimusic.android.model.FavoriteFolder
import com.hanversion.bilimusic.android.model.Playlist
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.viewmodel.AddToPlaylistViewModel
import com.hanversion.bilimusic.android.ui.viewmodel.LoginViewModel

@Composable
private fun SheetActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SheetHeader(track: Track) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(url = track.coverUrl, size = 56.dp, cornerRadius = 10.dp)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title.ifEmpty { "未命名视频" },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist.ifEmpty { "Bilibili 用户" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 曲目操作面板：播放、下一首、队列、歌单、喜欢、下载。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionSheet(
    track: Track,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleLike: () -> Unit,
    onDownload: () -> Unit,
    onOpenArtist: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.padding(bottom = 28.dp)) {
            SheetHeader(track)
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            SheetActionItem(Icons.Rounded.PlayArrow, "播放") { onPlay(); onDismiss() }
            SheetActionItem(Icons.Rounded.PlaylistPlay, "下一首播放") { onPlayNext(); onDismiss() }
            SheetActionItem(Icons.Rounded.QueueMusic, "加入播放队列") { onAddToQueue(); onDismiss() }
            SheetActionItem(Icons.Rounded.PlaylistAdd, "添加到歌单") { onAddToPlaylist(); onDismiss() }
            SheetActionItem(
                icon = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                label = if (isFavorite) "取消喜欢" else "喜欢",
            ) { onToggleLike(); onDismiss() }
            SheetActionItem(Icons.Rounded.Download, "下载到本地") { onDownload(); onDismiss() }
            if (onOpenArtist != null) {
                SheetActionItem(Icons.Rounded.Person, "查看 UP 主") { onOpenArtist(); onDismiss() }
            }
        }
    }
}

/** 添加到歌单：本地歌单 + 登录后的 B 站云收藏夹。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    track: Track,
    playlists: List<Playlist>,
    authState: AuthState,
    onDismiss: () -> Unit,
    onSelectPlaylist: (Playlist) -> Unit,
    onSelectFavorite: (FavoriteFolder) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    viewModel: AddToPlaylistViewModel = hiltViewModel(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    LaunchedEffect(authState.mid) {
        if (authState.isLoggedIn) viewModel.load(authState.mid)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 28.dp),
        ) {
            SheetHeader(track)
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            if (creating) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("歌单名") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = newName.isNotBlank(),
                        onClick = {
                            onCreatePlaylist(newName.trim())
                            newName = ""
                            creating = false
                        },
                    ) { Text("创建") }
                }
            } else {
                SheetActionItem(Icons.Rounded.Add, "新建歌单") { creating = true }
            }

            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                if (playlists.isEmpty()) {
                    item {
                        Text(
                            text = "还没有本地歌单",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                }
                items(playlists, key = { it.id }) { playlist ->
                    SheetActionItem(Icons.Rounded.QueueMusic, playlist.name) {
                        onSelectPlaylist(playlist)
                        onDismiss()
                    }
                }
                if (authState.isLoggedIn) {
                    item {
                        Text(
                            text = "B 站云收藏夹",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
                    }
                    if (loading) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center,
                            ) { CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp) }
                        }
                    }
                    items(folders, key = { it.id }) { folder ->
                        SheetActionItem(Icons.Rounded.Folder, folder.title) {
                            onSelectFavorite(folder)
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}

/** 播放队列面板。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    state: PlayerState,
    onDismiss: () -> Unit,
    onPlayIndex: (Int) -> Unit,
    onRemove: (Track) -> Unit,
    onClear: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 28.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "播放队列", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "${state.queue.size} 首",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { onClear(); onDismiss() }) { Text("清空") }
            }
            HorizontalDivider()
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                itemsIndexed(state.queue, key = { _, track -> track.id }) { index, track ->
                    TrackRow(
                        track = track,
                        onClick = { onPlayIndex(index) },
                        isPlaying = index == state.currentIndex,
                        trailing = {
                            IconButton(onClick = { onRemove(track) }) {
                                Icon(Icons.Rounded.Close, contentDescription = "移出队列")
                            }
                        },
                    )
                }
            }
        }
    }
}

/** 扫码登录面板。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginSheet(
    onDismiss: () -> Unit,
    onSuccess: () -> Unit,
    viewModel: LoginViewModel = hiltViewModel(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.start() }
    DisposableEffect(Unit) { onDispose { viewModel.cancel() } }
    LaunchedEffect(state.phase) {
        if (state.phase == LoginViewModel.Phase.SUCCEEDED) onSuccess()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = "登录 Bilibili", style = MaterialTheme.typography.titleLarge)
            Text(
                text = when (state.phase) {
                    LoginViewModel.Phase.LOADING -> "正在生成二维码…"
                    LoginViewModel.Phase.WAITING -> "请使用 Bilibili 手机客户端扫码"
                    LoginViewModel.Phase.SCANNED -> "已扫码，请在手机上确认登录"
                    LoginViewModel.Phase.EXPIRED -> "二维码已过期"
                    LoginViewModel.Phase.SUCCEEDED -> "登录成功"
                    LoginViewModel.Phase.FAILED -> state.message.ifEmpty { "登录失败" }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.phase == LoginViewModel.Phase.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Spacer(Modifier.height(4.dp))
            when (state.phase) {
                LoginViewModel.Phase.LOADING -> CircularProgressIndicator()
                LoginViewModel.Phase.WAITING, LoginViewModel.Phase.SCANNED ->
                    if (state.qrUrl.isNotEmpty()) QrCodeImage(content = state.qrUrl, size = 220.dp)
                LoginViewModel.Phase.EXPIRED, LoginViewModel.Phase.FAILED ->
                    Button(onClick = { viewModel.start() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("重新获取")
                    }
                LoginViewModel.Phase.SUCCEEDED -> Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(48.dp),
                )
            }
            Text(
                text = "登录后可以同步 B 站收藏夹、历史记录与关注动态",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Normal,
            )
        }
    }
}
