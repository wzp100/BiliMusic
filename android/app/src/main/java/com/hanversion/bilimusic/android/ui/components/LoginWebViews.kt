package com.hanversion.bilimusic.android.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.hanversion.bilimusic.android.core.PersistentCookieJar
import com.hanversion.bilimusic.android.data.CaptchaChallenge
import com.hanversion.bilimusic.android.data.LoginProtocol
import com.hanversion.bilimusic.android.ui.viewmodel.LoginViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject

@Composable
private fun LoginDialog(onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding()) { content() }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PassportDialog(
    page: LoginViewModel.WebPage,
    state: LoginViewModel.UiState,
    onClose: () -> Unit,
    onCheck: (String) -> Unit,
) {
    val manager = remember { CookieManager.getInstance() }
    var view by remember { mutableStateOf<WebView?>(null) }
    var ready by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    val header = { manager.getCookie(PersistentCookieJar.NAV.toString()).orEmpty() }
    val title = if (state.verification != null) "B 站安全验证" else "B 站网页登录"
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        var lastChecked = ""
        while (isActive) {
            delay(900)
            val current = header()
            if (current != lastChecked && LoginProtocol.webCookies(current).isNotEmpty()) {
                lastChecked = current
                onCheck(current)
            }
        }
    }
    LoginDialog(onClose) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "返回") }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = { error = ""; loading = true; view?.loadUrl(page.url) }, enabled = ready && !state.submitting) {
                Icon(Icons.Rounded.Refresh, "重新加载")
            }
            TextButton(onClick = { onCheck(header()) }, enabled = ready && !state.submitting) {
                Text(if (state.submitting) "检查中…" else "已完成")
            }
        }
        if (state.verifyingPhone) {
            TextButton(onClick = onClose, enabled = !state.submitting, modifier = Modifier.fillMaxWidth()) {
                Text("改用已绑定的手机号验证")
            }
        }
        if (loading || state.submitting) LinearProgressIndicator(Modifier.fillMaxWidth())
        val notice = error.ifEmpty { state.message }
        if (notice.isNotEmpty()) Text(notice, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    val browser = this
                    view = browser
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            if (!LoginProtocol.allowedPage(url)) {
                                view.stopLoading()
                                error = "验证页跳转到了不受支持的地址，请返回重试"
                            }
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (!request.isForMainFrame) return request.url.scheme != "https"
                            val blocked = !LoginProtocol.allowedPage(request.url.toString())
                            if (blocked) error = "此页面需要外部应用，请留在 B 站验证页完成登录"
                            return blocked
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            loading = false
                            android.util.Log.i("BiliLogin", "page=loaded")
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                            if (request.isForMainFrame) {
                                loading = false
                                error = "页面加载失败，请检查网络后重新加载"
                            }
                        }

                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                            if (request.isForMainFrame) error = "验证页返回 HTTP ${response.statusCode}，请重新加载或返回重试"
                        }
                    }
                    fun seed(index: Int) {
                        if (view !== browser) return
                        if (index < page.seed.size) {
                            manager.setCookie(PersistentCookieJar.PASSPORT.toString(), page.seed[index]) { seed(index + 1) }
                        } else if (LoginProtocol.allowedPage(page.url, entry = true)) {
                            ready = true
                            loadUrl(page.url)
                        }
                    }
                    manager.removeAllCookies { seed(0) }
                }
            },
            onRelease = {
                view = null
                it.stopLoading()
                it.destroy()
                manager.removeAllCookies(null)
            },
        )
    }
}

private class GeetestBridge(
    private val view: WebView,
    private val ready: () -> Unit,
    private val success: (String, String, String) -> Unit,
    private val failed: (String) -> Unit,
    private val close: () -> Unit,
) {
    private var closed = false
    fun dispose() { closed = true }

    private fun finish(action: () -> Unit) {
        view.post {
            if (!closed) {
                closed = true
                action()
            }
        }
    }

    @JavascriptInterface fun onReady() { view.post { if (!closed) ready() } }
    @JavascriptInterface fun onSuccess(challenge: String, validate: String, seccode: String) =
        finish { success(challenge, validate, seccode) }
    @JavascriptInterface fun onError(message: String) = finish { failed(message) }
    @JavascriptInterface fun onClose() = finish(close)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun GeetestDialog(
    challenge: CaptchaChallenge,
    onSuccess: (String, String, String) -> Unit,
    onFailed: (String) -> Unit,
    onClose: () -> Unit,
) {
    var loading by remember { mutableStateOf(true) }
    var bridge by remember { mutableStateOf<GeetestBridge?>(null) }
    LaunchedEffect(loading) {
        if (loading) {
            delay(20_000)
            onFailed("人机验证加载超时，请重试或使用 B 站网页登录")
        }
    }
    LoginDialog(onClose) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "返回") }
            Text("人机验证", style = MaterialTheme.typography.titleMedium)
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (url != GEETEST_ASSET) return
                            val args = listOf(challenge.gt, challenge.challenge).joinToString(",") { JSONObject.quote(it) }
                            view.evaluateJavascript("start($args)", null)
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                    }
                    val callbacks = GeetestBridge(this, {
                        loading = false
                        android.util.Log.i("BiliLogin", "page=captchaReady")
                    }, onSuccess, onFailed, onClose)
                    bridge = callbacks
                    addJavascriptInterface(callbacks, "Android")
                    loadUrl(GEETEST_ASSET)
                }
            },
            onRelease = {
                bridge?.dispose()
                it.removeJavascriptInterface("Android")
                it.stopLoading()
                it.destroy()
            },
        )
    }
}

private const val GEETEST_ASSET = "file:///android_asset/geetest.html"
