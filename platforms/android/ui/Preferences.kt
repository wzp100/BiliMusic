package music.bili.app

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.*
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import music.bili.core.*
import music.bili.core.Command
import music.bili.core.Settings
import music.bili.app.AndroidTheme as T
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CharacterCodingException

@Composable
private fun Section(title:String, modifier:Modifier=Modifier) {
    Text(title,modifier.padding(top=22.dp,bottom=6.dp),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
}
@Composable
private fun Option(id:String,title:String,value:Boolean,onChange:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().testTag(id).toggleable(value,role=Role.Switch,onValueChange=onChange),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f))
        Switch(value,onCheckedChange=null)
    }
}

private class ImportTooLarge : IOException()

// Providers need not advertise an accurate size. Limit the stream before
// UTF-8 decoding and read at most one extra byte to distinguish EOF.
internal fun readLibraryDocument(input: InputStream, limit: Int = 64 * 1024 * 1024): String {
    val bounded = object : FilterInputStream(input) {
        private var remaining = limit
        override fun read(): Int {
            val value = super.read()
            if (value >= 0 && --remaining < 0) throw ImportTooLarge()
            return value
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            val count = super.read(bytes, offset, minOf(length, remaining + 1))
            if (count > remaining) throw ImportTooLarge()
            if (count > 0) remaining -= count
            return count
        }
    }
    // A decoder reports malformed input instead of silently replacing it.
    return InputStreamReader(bounded, Charsets.UTF_8.newDecoder()).use { it.readText() }
}

@Composable
fun Preferences(c:MusicClient,n:Navigation) {
    val s=c.settings ?: return
    val ctx=LocalContext.current
    val endEditing=rememberEndEditing()
    val window=LocalWindowInfo.current
    val keyboard=LocalSoftwareKeyboardController.current
    val libraryFocus=remember { FocusRequester() }
    var headingFocused by remember { mutableStateOf(false) }
    var restoreHeading by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    var importOpen by remember{mutableStateOf(false)}
    var paste by remember{mutableStateOf("")}
    fun focusLibrary() {
        libraryFocus.requestFocus()
        keyboard?.hide()
    }
    fun documentReturned() {
        focusLibrary()
        restoreHeading = true
    }
    // Android may restore an editor after delivering the result. Keep focus
    // on the persistent heading when the returning window applies its changes.
    if (restoreHeading && window.isWindowFocused) {
        SideEffect {
            restoreHeading = false
            focusLibrary()
        }
    }
    val open=rememberLauncherForActivityResult(OpenDocument()) { uri ->
        documentReturned()
        if (uri!=null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                readLibraryDocument(checkNotNull(ctx.contentResolver.openInputStream(uri)))
            } }.onSuccess {
                // A slow provider must not pull focus back from new input.
                if (headingFocused) restoreHeading = true
                importOpen=false
                c.send(Command.ImportLibrary(it))
            }.onFailure {
                c.message = when (it) {
                    is CancellationException -> throw it
                    is ImportTooLarge -> "导入文件不能超过 64 MiB"
                    is CharacterCodingException -> "请选择 UTF-8 编码的文件"
                    else -> "无法读取文件"
                }
            }
        }
    }
    val save=rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
        documentReturned()
        val text=c.exported
        c.exported=null
        if (uri!=null && text!=null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                ctx.contentResolver.openOutputStream(uri,"wt")!!.bufferedWriter().use{it.write(text)}
            } }.onSuccess { c.message="导出成功" }.onFailure { c.message="无法写入文件" }
        }
    }
    fun update(value:Settings) {c.send(Command.SaveSettings(value))}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=T.spacingMedium)) {
        Heading("设置")
        Section("外观")
        Chips {
            Choice("settings.theme.system","系统",s.theme==Theme.SYSTEM){update(s.copy(theme=Theme.SYSTEM))}
            Choice("settings.theme.light","浅色",s.theme==Theme.LIGHT){update(s.copy(theme=Theme.LIGHT))}
            Choice("settings.theme","深色",s.theme==Theme.DARK){update(s.copy(theme=Theme.DARK))}
        }
        Text("宽屏侧栏",style=MaterialTheme.typography.labelLarge)
        Chips {
            Choice("sidebar.auto","自动",s.sidebarState==Sidebar.AUTO){update(s.copy(sidebarState=Sidebar.AUTO))}
            Choice("sidebar.expanded","展开",s.sidebarState==Sidebar.EXPANDED){update(s.copy(sidebarState=Sidebar.EXPANDED))}
            Choice("settings.sidebar","折叠",s.sidebarState==Sidebar.COLLAPSED){update(s.copy(sidebarState=Sidebar.COLLAPSED))}
        }
        Section("播放音质")
        QualityRow("settings.quality",s.playQuality){update(s.copy(playQuality=it))}
        Option("settings.autoplay","启动时继续播放",s.autoPlay){update(s.copy(autoPlay=it))}
        Option("settings.lyrics","显示歌词",s.showLyrics){update(s.copy(showLyrics=it))}
        Section("下载音质与目录")
        QualityRow("settings.download",s.downloadQuality){update(s.copy(downloadQuality=it))}
        val external=ctx.getExternalFilesDir("Music")
        Text(s.downloadDir.ifEmpty {"应用存储 · Downloads"},Modifier.testTag("dir.value"),
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Chips {
            Choice("dir.default","内部存储",s.downloadDir.isEmpty()){update(s.copy(downloadDir=""))}
            Choice("download.directory","离线音乐",s.downloadDir.endsWith("OfflineMusic")){c.send(Command.UseMusicFolder)}
            if(external!=null)Choice("dir.external","应用音乐目录",s.downloadDir==external.absolutePath){update(s.copy(downloadDir=external.absolutePath))}
        }
        Choice("download.move","迁移已有下载到当前目录"){
            n.confirm("将本应用下载的音频迁移到当前目录？不会改动旧版文件。"){c.send(Command.MoveDownloads)}
        }
        Section("资料库", Modifier.focusRequester(libraryFocus)
            .onFocusChanged { headingFocused = it.isFocused }.focusable())
        Chips {
            Choice("library.playlist.import","导入 JSON",importOpen){focusLibrary(); importOpen=!importOpen}
            Choice("library.playlist.export","导出歌单"){focusLibrary(); c.send(Command.ExportPlaylists)}
        }
        if(importOpen){
            Field("import.text","粘贴 JSON 或选择文件",paste){paste=it}
            Chips {
                Choice("import.apply","导入"){
                    focusLibrary()
                    if(paste.isNotBlank()){
                        c.send(Command.ImportLibrary(paste))
                        paste=""
                        importOpen=false
                    }
                }
                // Older Downloads providers may label JSON as binary data.
                Choice("import.open","选择文件"){focusLibrary(); open.launch(arrayOf("*/*"))}
            }
        }
        c.exported?.let { text ->
            SelectionContainer {
                Text(text,Modifier.fillMaxWidth().heightIn(max=148.dp).verticalScroll(rememberScrollState())
                    .testTag("export.text"),fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall)
            }
            Chips {
                Choice("export.save","存储文件"){focusLibrary(); save.launch("BiliMusic.json")}
                Choice("export.cancel","关闭"){focusLibrary(); c.exported=null}
            }
        }
        Account(c)
        Section("WebDAV 同步")
        var endpoint by remember(c.sync?.endpoint){mutableStateOf(c.sync?.endpoint.orEmpty())}
        var user by remember(c.sync?.username){mutableStateOf(c.sync?.username.orEmpty())}
        var password by remember{mutableStateOf("")}
        Field("dav.url","HTTPS 目录地址",endpoint,KeyboardType.Uri){endpoint=it}
        Field("dav.username","用户名",user){user=it}
        Field("dav.password","应用密码",password,KeyboardType.Password){password=it}
        Chips {
            Choice("sync.configure","保存配置"){
                endEditing()
                c.send(Command.ConfigureDav(endpoint,user,password))
                password=""
            }
            if(c.sync?.configured==true){
                Choice("sync.test","测试连接"){c.send(Command.Synchronize(SyncMode.TEST))}
                Choice("sync.clear","断开"){c.send(Command.ConfigureDav("","",""))}
            }
        }
        Option("settings.autosync","自动同步",s.autoSync){update(s.copy(autoSync=it))}
        if(c.sync?.configured==true){
            Text(c.sync?.message.orEmpty()+"  "+c.sync?.lastSync.orEmpty(),modifier=Modifier.testTag("sync.message"))
            Chips {
                Choice("sync.webdav","双向合并"){c.send(Command.Synchronize(SyncMode.MERGE))}
                Choice("sync.upload","上传"){n.confirm("用本地数据覆盖云端？"){c.send(Command.Synchronize(SyncMode.UPLOAD))}}
                Choice("sync.download","下载"){n.confirm("用云端数据覆盖本地？"){c.send(Command.Synchronize(SyncMode.DOWNLOAD))}}
            }
        }
        c.version?.let { info ->
            Section("关于 BiliMusic")
            Text("当前版本  v"+info.installed,Modifier.testTag("version.installed"))
            val openPage: (String) -> Unit = { url ->
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
                    .onFailure { c.message="无法打开浏览器" }
            }
            Chips {
                Choice("settings.update","检查更新"){c.send(Command.CheckRelease)}
                Choice("version.project","关于项目"){openPage(info.project)}
                Choice("version.releases","发行说明"){openPage(info.releases)}
            }
            info.latest?.let { tag ->
                Text((if(info.updateAvailable)"发现新版本  v" else "最新发布  v")+tag,Modifier.testTag("version.latest"))
            }
        }
        Spacer(Modifier.height(56.dp))
    }
}

@Composable
private fun QualityRow(id:String,q:Quality,choose:(Quality)->Unit) {
    Chips {
        Choice(id+".standard","标准",q==Quality.STANDARD){choose(Quality.STANDARD)}
        Choice(id+".high","高品质",q==Quality.HIGH){choose(Quality.HIGH)}
        Choice(id,"无损",q==Quality.LOSSLESS){choose(Quality.LOSSLESS)}
    }
}

@Composable
private fun rememberEndEditing(): () -> Unit {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    return remember(keyboard, focus) {
        {
            keyboard?.hide()
            focus.clearFocus()
        }
    }
}

@Composable
private fun Field(id:String,label:String,value:String,type:KeyboardType=KeyboardType.Text,change:(String)->Unit) {
    val endEditing = rememberEndEditing()
    OutlinedTextField(
        value, change, Modifier.fillMaxWidth().padding(vertical=3.dp).testTag(id),
        label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { endEditing() }),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None
    )
}

@Composable
internal fun Account(c: MusicClient, createWebView: (Context) -> WebView = { WebView(it) }) {
    val state=c.auth ?: return
    val ctx=LocalContext.current
    val endEditing=rememberEndEditing()
    var unavailable by remember(ctx, state.challenge) { mutableStateOf(false) }
    var username by remember{mutableStateOf("")}
    var password by remember{mutableStateOf("")}
    var country by remember{mutableStateOf("86")}
    var code by remember{mutableStateOf("")}
    Section("B 站账号")
    Text(when(state.phase) {
        LoginPhase.GUEST -> "未登录"
        LoginPhase.WAITING -> "请用哔哩哔哩扫码"
        LoginPhase.SCANNED -> "请在手机确认"
        LoginPhase.EXPIRED -> "二维码已过期"
        LoginPhase.CAPTCHA -> when {
            unavailable -> "无法打开人机验证"
            state.challenge.isEmpty() -> "请继续登录"
            else -> "请完成验证"
        }
        LoginPhase.CODE_SENT -> "已发送验证码"
        LoginPhase.SIGNED_IN -> state.name
    },Modifier.testTag("auth.status"))
    Chips {
        if(state.phase==LoginPhase.SIGNED_IN) Choice("auth.logout","退出登录"){c.send(Command.Logout)}
        else Choice("auth.qr","扫码登录"){c.send(Command.LoginQr)}
        Choice("auth.refresh","刷新状态"){c.send(Command.RefreshSession)}
    }
    if(state.qr.isNotEmpty()) Canvas(Modifier.size(224.dp).background(Color.White).testTag("auth.code")){
        val cell=size.width/(state.qr.size+8)
        state.qr.forEachIndexed { y,row -> row.forEachIndexed { x,ch ->
            if(ch=='1')drawRect(Color.Black,Offset((x+4)*cell,(y+4)*cell),Size(cell+.1f,cell+.1f))
        }}
    }
    if(state.phase!=LoginPhase.SIGNED_IN){
        Field("auth.username","账号或手机号",username){username=it}
        Field("auth.secret","密码",password,KeyboardType.Password){password=it}
        if (state.challenge.isNotEmpty()) {
            if (unavailable) {
                Text("请启用或更新系统 WebView 后重试，也可选择扫码登录。", Modifier.testTag("auth.webview.unavailable"))
            } else {
                Verification(c, state.challenge, createWebView) { unavailable = true }
            }
        }
        if(state.verificationUrl.isNotEmpty()) TextButton({ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(state.verificationUrl)))}){Text("继续安全验证")}
        Chips {
            Choice("auth.captcha","人机验证") {
                endEditing()
                if (unavailable) unavailable = false else c.send(Command.BeginVerification)
            }
            Choice("auth.password","密码登录"){endEditing(); c.send(Command.LoginPassword(username,password));password=""}
        }
        Field("auth.country","区号",country,KeyboardType.Phone){country=it}
        Field("auth.sms.code","短信验证码",code,KeyboardType.Number){code=it}
        Chips {
            Choice("auth.sms","发送验证码"){endEditing(); c.send(Command.SendSms(country,username))}
            Choice("auth.sms.login","短信登录"){endEditing(); c.send(Command.LoginSms(code));code=""}
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Verification(
    c: MusicClient,
    html: String,
    create: (Context) -> WebView,
    unavailable: () -> Unit
) {
    key(html) {
        var opened by remember { mutableStateOf(false) }
        // A system image may advertise android.software.webview without an
        // enabled provider. Only expose a challenge after a real load request.
        AndroidView(
            factory = { context ->
                val container = FrameLayout(context)
                try {
                    val page = create(context)
                    container.addView(page)
                    page.settings.apply {
                        javaScriptEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                    }
                    page.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val url = request.url
                            if (request.isForMainFrame && url.scheme == "bilimusic-verify" && url.host == "success") {
                                c.send(Command.CompleteVerification(
                                    url.getQueryParameter("geetest_challenge").orEmpty(),
                                    url.getQueryParameter("geetest_validate").orEmpty(),
                                    url.getQueryParameter("geetest_seccode").orEmpty()
                                ))
                            }
                            return request.isForMainFrame
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            unavailable()
                            return true
                        }
                    }
                    page.loadDataWithBaseURL("https://verify.invalid/", html, "text/html", "UTF-8", null)
                    opened = true
                } catch (_: RuntimeException) {
                    unavailable()
                } catch (_: LinkageError) {
                    unavailable()
                }
                container
            },
            modifier = Modifier.fillMaxWidth().height(340.dp)
                .then(if (opened) Modifier.testTag("auth.challenge") else Modifier),
            onRelease = { container ->
                val page = container.getChildAt(0) as? WebView
                container.removeAllViews()
                page?.destroy()
            }
        )
    }
}
