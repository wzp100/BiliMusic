package com.hanversion.bilimusic.android.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hanversion.bilimusic.android.BuildConfig
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.DownloadManager
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.data.SyncController
import com.hanversion.bilimusic.android.data.SyncDirection
import com.hanversion.bilimusic.android.data.WebDavConfig
import com.hanversion.bilimusic.android.model.AppSettings
import com.hanversion.bilimusic.android.model.AudioQuality
import com.hanversion.bilimusic.android.model.ThemeMode
import com.hanversion.bilimusic.android.ui.components.ConfirmClearDialog
import com.hanversion.bilimusic.android.ui.components.PageHeading
import com.hanversion.bilimusic.android.ui.components.SectionHeader
import com.hanversion.bilimusic.android.ui.components.SegmentedPicker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val library: LibraryStore,
    private val sync: SyncController,
    private val auth: AuthRepository,
    private val downloads: DownloadManager,
) : ViewModel() {

    val settings = library.settings
    val authState = auth.state
    val syncState = sync.state
    val downloadCount: StateFlow<Int> = downloads.items
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _message = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val message: SharedFlow<String> = _message.asSharedFlow()

    fun updateSettings(patch: (AppSettings) -> AppSettings) = library.updateSettings(patch)

    fun logout() {
        auth.logout()
        emit("已退出登录")
    }

    fun checkLogin() {
        viewModelScope.launch { auth.refresh() }
    }

    fun saveWebDav(config: WebDavConfig) {
        viewModelScope.launch {
            val warning = sync.saveConfig(config)
            emit(warning ?: "WebDAV 配置已保存")
        }
    }

    fun clearWebDav() {
        sync.clearConfig()
        emit("已清除 WebDAV 配置")
    }

    fun testWebDav(draft: WebDavConfig) {
        viewModelScope.launch {
            emit(sync.testConnection(draft) ?: "连接成功")
        }
    }

    fun sync(direction: SyncDirection) {
        viewModelScope.launch { emit(sync.run(direction)) }
    }

    fun exportPlaylists(): String = library.exportPlaylistsJson()

    fun importPlaylists(text: String) {
        viewModelScope.launch {
            runCatching { library.importPlaylists(text) }
                .onSuccess { emit("已导入 ${it.first} 个歌单，跳过 ${it.second} 个") }
                .onFailure { emit(it.message ?: "导入失败") }
        }
    }

    fun clearDownloads() {
        downloads.removeAll()
        emit("已清空下载")
    }

    private fun emit(message: String) {
        _message.tryEmit(message)
    }
}

/** 设置：账号、外观、播放、下载、歌单导入导出与 WebDAV 同步。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onOpenLogin: () -> Unit,
    onMessage: (String) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val auth by viewModel.authState.collectAsStateWithLifecycle()
    val sync by viewModel.syncState.collectAsStateWithLifecycle()
    val downloadCount by viewModel.downloadCount.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var confirmClear by remember { mutableStateOf(false) }
    var playQualityDialog by remember { mutableStateOf(false) }
    var downloadQualityDialog by remember { mutableStateOf(false) }

    var webDavUrl by remember(sync.config.url) { mutableStateOf(sync.config.url) }
    var webDavUser by remember(sync.config.username) { mutableStateOf(sync.config.username) }
    var webDavpassword by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        viewModel.message.collect { onMessage(it) }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = viewModel.exportPlaylists()
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }.isSuccess
        onMessage(if (ok) "歌单已导出" else "导出失败")
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text == null) onMessage("读取文件失败") else viewModel.importPlaylists(text)
    }

    if (confirmClear) {
        ConfirmClearDialog(
            title = "清空本地下载？",
            message = "将移除所有已下载的音频文件。",
            onConfirm = viewModel::clearDownloads,
            onDismiss = { confirmClear = false },
        )
    }
    if (playQualityDialog) {
        ChoiceDialog(
            title = "播放音质",
            options = AudioQuality.entries.map { it to it.label },
            selected = settings.playQuality,
            onSelect = { viewModel.updateSettings { s -> s.copy(playQuality = it) } },
            onDismiss = { playQualityDialog = false },
        )
    }
    if (downloadQualityDialog) {
        ChoiceDialog(
            title = "下载音质",
            options = AudioQuality.entries.map { it to it.label },
            selected = settings.downloadQuality,
            onSelect = { viewModel.updateSettings { s -> s.copy(downloadQuality = it) } },
            onDismiss = { downloadQualityDialog = false },
        )
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 780.dp).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { PageHeading("设置", eyebrow = "Preferences") }
            item {
                SettingsGroup("账号", Icons.Rounded.AccountCircle) {
                    ListItem(
                        headlineContent = { Text(auth.username) },
                        supportingContent = {
                            Text(when {
                                auth.loading -> "正在检查登录状态…"
                                auth.checkFailed -> "暂时无法确认登录状态，请检查网络后重试"
                                auth.isLoggedIn -> "已登录 Bilibili"
                                else -> "登录后同步收藏夹、历史与关注动态"
                            })
                        },
                        leadingContent = {
                            if (auth.avatar.isNotEmpty()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(context).data(auth.avatar).crossfade(true).build(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(44.dp).clip(CircleShape),
                                )
                            } else {
                                Icon(Icons.Rounded.AccountCircle, null, Modifier.size(40.dp))
                            }
                        },
                        trailingContent = {
                            when {
                                auth.loading -> Unit
                                auth.checkFailed -> Row {
                                    TextButton(onClick = viewModel::checkLogin) { Text("重试") }
                                    TextButton(onClick = viewModel::logout) { Text("退出") }
                                }
                                auth.isLoggedIn -> TextButton(onClick = viewModel::logout) { Text("退出") }
                                else -> Button(onClick = onOpenLogin) { Text("登录") }
                            }
                        },
                    )
                }
            }
            item {
                SettingsGroup("外观", Icons.Rounded.Palette) {
                    SegmentedPicker(ThemeMode.entries.map { it.label }, settings.theme.ordinal) { index ->
                        viewModel.updateSettings { it.copy(theme = ThemeMode.entries[index]) }
                    }
                }
            }
            item {
                SettingsGroup("播放", Icons.Rounded.PlayCircle) {
                    ListItem(
                        headlineContent = { Text("播放音质") },
                        supportingContent = { Text(settings.playQuality.label) },
                        modifier = Modifier.clickable { playQualityDialog = true },
                    )
                    SettingsSwitch("自动播放", "关闭后选歌只载入，点击播放才开始", settings.autoPlay) { value ->
                        viewModel.updateSettings { it.copy(autoPlay = value) }
                    }
                    SettingsSwitch("显示歌词", "打开播放页时默认显示歌词", settings.showLyrics) { value ->
                        viewModel.updateSettings { it.copy(showLyrics = value) }
                    }
                }
            }
            item {
                SettingsGroup("下载", Icons.Rounded.Download) {
                    ListItem(
                        headlineContent = { Text("下载音质") },
                        supportingContent = { Text(settings.downloadQuality.label) },
                        modifier = Modifier.clickable { downloadQualityDialog = true },
                    )
                    ListItem(
                        headlineContent = { Text("本地下载") },
                        supportingContent = { Text("已下载 $downloadCount 首") },
                        trailingContent = {
                            TextButton(
                                enabled = downloadCount > 0,
                                onClick = { confirmClear = true },
                            ) { Text("清空") }
                        },
                    )
                }
            }
            item {
                SettingsGroup("歌单", Icons.Rounded.LibraryMusic) {
                    ListItem(
                        headlineContent = { Text("导入歌单") },
                        supportingContent = { Text("从 JSON 文件导入本地歌单") },
                        trailingContent = {
                            TextButton(onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) }) {
                                Text("导入")
                            }
                        },
                    )
                    ListItem(
                        headlineContent = { Text("导出歌单") },
                        supportingContent = { Text("导出为 JSON 文件，可用于其它设备") },
                        trailingContent = {
                            TextButton(onClick = { exportLauncher.launch("bilimusic-playlists.json") }) {
                                Text("导出")
                            }
                        },
                    )
                }
            }
            item {
                SettingsGroup("WebDAV 同步", Icons.Rounded.CloudSync) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        OutlinedTextField(
                            value = webDavUrl,
                            onValueChange = { webDavUrl = it },
                            label = { Text("服务器地址") },
                            placeholder = { Text("https://dav.example.com/dav") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = webDavUser,
                            onValueChange = { webDavUser = it },
                            label = { Text("账号") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                        )
                        OutlinedTextField(
                            value = webDavpassword,
                            onValueChange = { webDavpassword = it },
                            label = { Text("密码 / 应用密码") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                        )
                        FlowRow(
                            modifier = Modifier.padding(top = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    viewModel.saveWebDav(
                                        WebDavConfig(webDavUrl, webDavUser, webDavpassword),
                                    )
                                    webDavpassword = ""
                                },
                            ) { Text("保存") }
                            OutlinedButton(
                                onClick = {
                                    viewModel.testWebDav(
                                        WebDavConfig(webDavUrl, webDavUser, webDavpassword),
                                    )
                                },
                            ) { Text("测试连接") }
                            if (sync.isConfigured) {
                                TextButton(onClick = viewModel::clearWebDav) { Text("清除") }
                            }
                        }
                    }
                    SettingsSwitch("自动同步", "歌单或喜欢发生变化后自动双向合并", settings.autoSync) { value ->
                        viewModel.updateSettings { it.copy(autoSync = value) }
                    }
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            enabled = sync.isConfigured && !sync.isSyncing,
                            onClick = { viewModel.sync(SyncDirection.BIDIRECTIONAL) },
                        ) { Text(if (sync.isSyncing) "同步中…" else "双向合并") }
                        OutlinedButton(
                            enabled = sync.isConfigured && !sync.isSyncing,
                            onClick = { viewModel.sync(SyncDirection.UPLOAD) },
                        ) { Text("上传") }
                        OutlinedButton(
                            enabled = sync.isConfigured && !sync.isSyncing,
                            onClick = { viewModel.sync(SyncDirection.DOWNLOAD) },
                        ) { Text("下载") }
                    }
                    Text(
                        text = buildString {
                            append(if (sync.lastSync.isEmpty()) "尚未同步" else "上次同步：${sync.lastSync}")
                            sync.lastError?.let { append("\n错误：$it") }
                            sync.lastMessage?.let { append("\n$it") }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
            item {
                SettingsGroup("关于", Icons.Rounded.Info) {
                    ListItem(
                        headlineContent = { Text("BiliMusic Android") },
                        supportingContent = { Text("版本 ${BuildConfig.VERSION_NAME}") },
                    )
                    Text(
                        text = "把 Bilibili 变成一座像 Apple Music 一样顺手的音乐资料库。\n" +
                            "音源与账号数据来自 Bilibili，歌词来自 OIAPI 与 B 站官方字幕。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitch(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    )
}

@Composable
private fun SettingsGroup(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)),
        shadowElevation = 1.dp,
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            SectionHeader(title, icon = icon)
            content()
        }
    }
}

@Composable
private fun <T> ChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.selectableGroup()) {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = value == selected, role = Role.RadioButton) {
                                onSelect(value)
                                onDismiss()
                            }
                            .padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
