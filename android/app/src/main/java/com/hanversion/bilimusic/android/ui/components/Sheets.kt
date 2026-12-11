package com.hanversion.bilimusic.android.ui.components

import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hanversion.bilimusic.android.data.AuthState
import com.hanversion.bilimusic.android.data.CaptchaChallenge
import com.hanversion.bilimusic.android.data.Country
import com.hanversion.bilimusic.android.model.FavoriteFolder
import com.hanversion.bilimusic.android.model.Playlist
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.viewmodel.AddToPlaylistViewModel
import com.hanversion.bilimusic.android.ui.viewmodel.LoginViewModel
import kotlinx.coroutines.flow.MutableSharedFlow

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

/** 登录面板：扫码 / 密码 / 短信三种方式。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginSheet(
    onDismiss: () -> Unit,
    onSuccess: () -> Unit,
    viewModel: LoginViewModel = hiltViewModel(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val state by viewModel.state.collectAsStateWithLifecycle()

    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var tel by remember { mutableStateOf("") }
    var smsCode by remember { mutableStateOf("") }
    var country by remember { mutableStateOf<Country?>(null) }
    var countryMenu by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.start() }
    DisposableEffect(Unit) { onDispose { viewModel.cancel() } }
    LaunchedEffect(state.succeeded) { if (state.succeeded) onSuccess() }

    val selectedCountry = country ?: state.countries.firstOrNull { it.code == "86" } ?: state.countries.firstOrNull()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 660.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = "登录 Bilibili", style = MaterialTheme.typography.titleLarge)

            TabRow(selectedTabIndex = state.mode.ordinal) {
                LoginViewModel.Mode.entries.forEach { mode ->
                    Tab(
                        selected = state.mode == mode,
                        onClick = { viewModel.setMode(mode) },
                        text = { Text(mode.label) },
                    )
                }
            }

            when (state.mode) {
                LoginViewModel.Mode.QR -> QrLoginContent(state = state, onRefresh = viewModel::refreshQr)
                LoginViewModel.Mode.PASSWORD -> PasswordLoginContent(
                    state = state,
                    username = username,
                    onUsernameChange = { username = it },
                    password = password,
                    onPasswordChange = { password = it },
                    onSubmit = { viewModel.loginWithPassword(username, password) },
                    viewModel = viewModel,
                )
                LoginViewModel.Mode.SMS -> SmsLoginContent(
                    state = state,
                    tel = tel,
                    onTelChange = { tel = it },
                    code = smsCode,
                    onCodeChange = { smsCode = it },
                    country = selectedCountry,
                    countryMenu = countryMenu,
                    onCountryMenuChange = { countryMenu = it },
                    onCountrySelected = { country = it },
                    onSend = { viewModel.sendSms(tel, selectedCountry?.id ?: 1) },
                    onSubmit = { viewModel.loginWithSms(tel, selectedCountry?.id ?: 1, smsCode) },
                    viewModel = viewModel,
                )
            }

            if (state.message.isNotEmpty()) {
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.messageIsInfo) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
                if (state.message.contains("风险")) {
                    TextButton(onClick = { viewModel.setMode(LoginViewModel.Mode.QR) }) {
                        Text("改用扫码登录")
                    }
                }
            }
        }
    }
}

@Composable
private fun QrLoginContent(
    state: LoginViewModel.UiState,
    onRefresh: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = when (state.qrPhase) {
                LoginViewModel.QrPhase.LOADING -> "正在获取二维码…"
                LoginViewModel.QrPhase.WAITING -> "请使用 Bilibili 手机客户端扫码"
                LoginViewModel.QrPhase.SCANNED -> "已扫码，请在手机上确认登录"
                LoginViewModel.QrPhase.SUCCEEDED -> "登录成功"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(modifier = Modifier.size(250.dp), contentAlignment = Alignment.Center) {
            if (state.qrUrl.isNotEmpty()) {
                QrCodeImage(content = state.qrUrl, size = 250.dp)
            }
            if (state.qrPhase == LoginViewModel.QrPhase.LOADING) {
                CircularProgressIndicator()
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "二维码将在 ${state.qrSecondsLeft / 60}:${"%02d".format(state.qrSecondsLeft % 60)} 后自动刷新",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = "立即刷新")
            }
        }
    }
}

@Composable
private fun PasswordLoginContent(
    state: LoginViewModel.UiState,
    username: String,
    onUsernameChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    onSubmit: () -> Unit,
    viewModel: LoginViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = username,
            onValueChange = onUsernameChange,
            label = { Text("手机号或邮箱") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = { Text("密码") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        GeetestSection(state = state, viewModel = viewModel)
        Button(
            onClick = onSubmit,
            enabled = !state.submitting,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (state.submitting) "登录中…" else "登录") }
    }
}

@Composable
private fun SmsLoginContent(
    state: LoginViewModel.UiState,
    tel: String,
    onTelChange: (String) -> Unit,
    code: String,
    onCodeChange: (String) -> Unit,
    country: Country?,
    countryMenu: Boolean,
    onCountryMenuChange: (Boolean) -> Unit,
    onCountrySelected: (Country) -> Unit,
    onSend: () -> Unit,
    onSubmit: () -> Unit,
    viewModel: LoginViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                OutlinedButton(onClick = { onCountryMenuChange(true) }) {
                    Text(country?.let { "${it.name} +${it.code}" } ?: "选择地区")
                }
                DropdownMenu(expanded = countryMenu, onDismissRequest = { onCountryMenuChange(false) }) {
                    state.countries.forEach { item ->
                        DropdownMenuItem(
                            text = { Text("${item.name} +${item.code}") },
                            onClick = {
                                onCountrySelected(item)
                                onCountryMenuChange(false)
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = tel,
                onValueChange = onTelChange,
                label = { Text("手机号") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.weight(1f),
            )
        }
        GeetestSection(state = state, viewModel = viewModel)
        Button(
            onClick = onSend,
            enabled = !state.submitting && state.smsCooldown == 0,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                when {
                    state.smsCooldown > 0 -> "${state.smsCooldown} 秒后可重发"
                    state.submitting -> "发送中…"
                    else -> "获取验证码"
                },
            )
        }
        OutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            label = { Text("短信验证码") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = onSubmit,
            enabled = !state.submitting && state.smsSent,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (state.submitting) "登录中…" else "登录") }
    }
}

/** 人机验证区域：加载中 / 已完成 / 极验组件 / 失败重试。 */
@Composable
private fun GeetestSection(
    state: LoginViewModel.UiState,
    viewModel: LoginViewModel,
) {
    when {
        state.captchaLoading -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(text = "正在加载人机验证…", style = MaterialTheme.typography.bodySmall)
        }
        state.captchaVerified -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(text = "人机验证已完成", style = MaterialTheme.typography.bodySmall)
        }
        state.captcha != null -> GeetestWebView(
            challenge = state.captcha,
            onSuccess = viewModel::onGeetestSuccess,
            onFailed = viewModel::onGeetestFailed,
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp),
        )
        state.smsSent -> TextButton(onClick = viewModel::loadCaptcha) {
            Text("重新发送需要再次完成人机验证")
        }
        else -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "人机验证加载失败",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = viewModel::loadCaptcha) { Text("重试") }
        }
    }
}

private sealed interface GeetestEvent {
    data object Ready : GeetestEvent
    data class Success(val validate: String, val seccode: String) : GeetestEvent
    data class Failed(val message: String) : GeetestEvent
}

private class GeetestBridge(private val events: MutableSharedFlow<GeetestEvent>) {
    @JavascriptInterface
    fun onReady() {
        events.tryEmit(GeetestEvent.Ready)
    }

    @JavascriptInterface
    fun onSuccess(validate: String, seccode: String) {
        events.tryEmit(GeetestEvent.Success(validate, seccode))
    }

    @JavascriptInterface
    fun onError(message: String) {
        events.tryEmit(GeetestEvent.Failed(message))
    }
}

/**
 * 极验人机验证。
 *
 * B 站目前只下发极验（滑块 / 点击验证），没有可以直接显示的图片验证码，
 * 所以在一个只加载本地页面与极验脚本的 WebView 里完成验证，结果通过 JS 桥回传。
 */
@Composable
fun GeetestWebView(
    challenge: CaptchaChallenge,
    onSuccess: (String, String) -> Unit,
    onFailed: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val events = remember { MutableSharedFlow<GeetestEvent>(extraBufferCapacity = 8) }
    val bridge = remember { GeetestBridge(events) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageReady by remember { mutableStateOf(false) }

    LaunchedEffect(events) {
        events.collect { event ->
            when (event) {
                is GeetestEvent.Ready -> Unit
                is GeetestEvent.Success -> onSuccess(event.validate, event.seccode)
                is GeetestEvent.Failed -> onFailed(event.message)
            }
        }
    }

    LaunchedEffect(pageReady, challenge) {
        val view = webView ?: return@LaunchedEffect
        if (!pageReady) return@LaunchedEffect
        view.evaluateJavascript("start('${challenge.gt}', '${challenge.challenge}')", null)
    }

    AndroidView(
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        pageReady = true
                    }

                    // 只允许停留在本地验证页，避免跳到其它页面。
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                }
                addJavascriptInterface(bridge, "Android")
                loadUrl("file:///android_asset/geetest.html")
                webView = this
            }
        },
        modifier = modifier,
    )

    DisposableEffect(Unit) {
        onDispose {
            webView?.destroy()
            webView = null
        }
    }
}
