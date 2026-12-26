package com.hanversion.bilimusic.android.core

import android.content.Context
import com.hanversion.bilimusic.android.model.UserInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 直接访问 Bilibili 接口的会话层。
 *
 * Electron 版靠主进程 `webRequest` 注入 Referer/Origin 并回写 CORS 头绕过限制，
 * Android 原生没有这层，改为在 OkHttp 里统一注入 Referer、浏览器 UA 与 Cookie，
 * Cookie 持久化到应用私有目录，扫码登录后可直接复用。
 */
@Singleton
class BiliSession internal constructor(
    val cookieJar: PersistentCookieJar,
    private val transport: OkHttpClient = OkHttpClient(),
) {
    @Inject constructor(@ApplicationContext context: Context) :
        this(PersistentCookieJar(sessionFile(context)))

    val client: OkHttpClient = transport.newBuilder()
        .cookieJar(cookieJar)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val original = chain.request()
            val builder = original.newBuilder()
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json, text/plain, */*")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .header("Origin", if (original.url.host == "passport.bilibili.com") PASSPORT else "https://www.bilibili.com")
            if (original.header("Referer") == null) {
                builder.header("Referer", "https://www.bilibili.com")
            }
            chain.proceed(builder.build())
        }
        .build()

    internal fun forLogin(): BiliSession = BiliSession(
        cookieJar.forLogin(),
        transport.newBuilder().callTimeout(20, TimeUnit.SECONDS).retryOnConnectionFailure(false).build(),
    )

    /** 扫码轮询不能跟随 302：登录 Cookie 就在重定向响应里下发。 */
    private val noRedirectClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val _user = MutableStateFlow(UserInfo())
    val user: StateFlow<UserInfo> = _user.asStateFlow()

    val currentUser: UserInfo get() = _user.value
    val isLoggedIn: Boolean get() = _user.value.isLogin

    private val wbiMutex = Mutex()
    private var wbiKeys: Pair<String, String>? = null
    private var wbiFetchedAt = 0L

    private val bootstrapMutex = Mutex()
    private var lastCookieBootstrapAt = 0L

    fun apply(user: UserInfo) {
        _user.value = user
    }

    fun csrfToken(): String? = cookieJar.loadForRequest(PersistentCookieJar.NAV)
        .firstOrNull { it.name == "bili_jct" }?.value

    fun clearLoginCookies() {
        cookieJar.clearLoginCookies()
        _user.value = UserInfo()
    }

    // MARK: - 请求

    suspend fun send(
        path: String,
        base: String = API,
        params: Map<String, String> = emptyMap(),
        referer: String? = null,
        method: String = "GET",
        form: Map<String, String>? = null,
        allowNonZeroCode: Boolean = false,
    ): JsonElement = withContext(Dispatchers.IO) {
        ensureWebCookies()
        val url = buildUrl(base, path, params)
        val body = form?.let { values ->
            FormBody.Builder().apply { values.forEach { (key, value) -> add(key, value) } }.build()
        }
        val request = Request.Builder()
            .url(url)
            .method(method, body)
            .apply {
                referer?.let { header("Referer", it) }
                csrfToken()?.let { header("X-Csrf-Token", it) }
            }
            .build()
        perform(request, path, allowNonZeroCode)
    }

    /** 直接请求一个完整 URL（音乐中心等场景）。 */
    suspend fun sendRaw(
        urlString: String,
        params: Map<String, String> = emptyMap(),
        referer: String? = null,
        allowNonZeroCode: Boolean = false,
    ): JsonElement = withContext(Dispatchers.IO) {
        ensureWebCookies()
        val base = urlString.toHttpUrlOrNull() ?: throw BiliError.Transport("非法地址 $urlString")
        val url = base.newBuilder()
            .apply { params.forEach { (key, value) -> addQueryParameter(key, value) } }
            .build()
        val request = Request.Builder()
            .url(url)
            .apply { referer?.let { header("Referer", it) } }
            .build()
        perform(request, urlString, allowNonZeroCode)
    }

    suspend fun sendText(urlString: String, referer: String? = null): String = withContext(Dispatchers.IO) {
        ensureWebCookies()
        val request = Request.Builder()
            .url(urlString)
            .header("Accept", "text/html,application/xhtml+xml")
            .apply { referer?.let { header("Referer", it) } }
            .build()
        val response = execute(request)
        response.use {
            if (it.code !in 200..299) throw BiliError.Transport("HTTP ${it.code}")
            it.body?.string() ?: ""
        }
    }

    /**
     * 表单 POST，原样返回整段 JSON。
     * 登录类接口需要同时读取根对象的 code / message 与 data，不能在校验 code 后只返回 data。
     */
    suspend fun postForm(
        path: String,
        form: Map<String, String>,
        base: String = API,
        referer: String? = null,
    ): JsonObject = withContext(Dispatchers.IO) {
        ensureWebCookies()
        val body = FormBody.Builder()
            .apply { form.forEach { (key, value) -> add(key, value) } }
            .build()
        val request = Request.Builder()
            .url(base + path)
            .post(body)
            .apply {
                referer?.let { header("Referer", it) }
                csrfToken()?.let { header("X-Csrf-Token", it) }
            }
            .build()
        val response = execute(request)
        response.use {
            val text = it.body?.string() ?: ""
            runCatching { Json.parseToJsonElement(text).asObject() }.getOrNull()
                ?: throw BiliError.Decode("登录服务响应异常（HTTP ${it.code}），请稍后重试")
        }
    }

    private fun buildUrl(base: String, path: String, params: Map<String, String>): String {
        val parsed = (base + path).toHttpUrlOrNull() ?: throw BiliError.Transport("非法地址 $base$path")
        if (params.isEmpty()) return parsed.toString()
        return parsed.newBuilder()
            .apply {
                params.entries.sortedBy { it.key }.forEach { (key, value) -> addQueryParameter(key, value) }
            }
            .build()
            .toString()
    }

    private fun execute(request: Request): okhttp3.Response = try {
        client.newCall(request).execute()
    } catch (error: IOException) {
        throw BiliError.Transport(error.message ?: error::class.java.simpleName)
    }

    private fun perform(request: Request, path: String, allowNonZeroCode: Boolean): JsonElement {
        val response = execute(request)
        response.use {
            val text = it.body?.string() ?: ""
            val json = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            val obj = json as? JsonObject ?: throw BiliError.Decode("服务响应异常（HTTP ${it.code}）")
            val code = obj["code"].int()
            if (code != 0 && !allowNonZeroCode) {
                throw BiliError.Api(code, obj["message"].string().ifEmpty { "未知错误" }, path)
            }
            return obj["data"] ?: obj
        }
    }

    /** 不校验 code 的原始 JSON（nav 未登录时返回 -101，但 wbi_img 依然有效）。 */
    private fun rawJson(path: String): JsonObject {
        val request = Request.Builder().url(buildUrl(API, path, emptyMap())).build()
        val response = execute(request)
        response.use {
            val text = it.body?.string() ?: ""
            return runCatching { Json.parseToJsonElement(text).asObject() }.getOrNull() ?: JsonObject(emptyMap())
        }
    }

    // MARK: - Cookie 预热

    /**
     * 首次请求前访问首页，取得 B 站风控所需的 buvid3 / b_nut。
     *
     * 排行和推荐接口对没有站点 Cookie 的新会话会返回 -352 / -412；
     * nav 等接口虽然可用，却不会下发这些 Cookie，所以必须单独预热。
     */
    private suspend fun ensureWebCookies() {
        if (cookieJar.cookie("buvid3") != null && cookieJar.cookie("b_nut") != null) return
        val now = System.currentTimeMillis()
        val shouldBootstrap = bootstrapMutex.withLock {
            if (now - lastCookieBootstrapAt < COOKIE_BOOTSTRAP_TTL) false else {
                lastCookieBootstrapAt = now
                true
            }
        }
        if (!shouldBootstrap) return
        runCatching {
            withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url("https://www.bilibili.com/")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .build()
                client.newCall(request).execute().use { it.body?.string() }
            }
        }
    }

    // MARK: - WBI 签名

    private suspend fun wbiKeys(): Pair<String, String> = wbiMutex.withLock {
        val cached = wbiKeys
        if (cached != null && System.currentTimeMillis() - wbiFetchedAt < WBI_TTL) return@withLock cached

        val data = rawJson("/x/web-interface/nav")["data"].asObject()
        val wbi = data["wbi_img"].asObject()
        val imgKey = keyFromUrl(wbi["img_url"].string())
        val subKey = keyFromUrl(wbi["sub_url"].string())
        if (imgKey.isEmpty() || subKey.isEmpty()) throw BiliError.Decode("nav 未返回 wbi_img")

        val keys = imgKey to subKey
        wbiKeys = keys
        wbiFetchedAt = System.currentTimeMillis()
        keys
    }

    private fun keyFromUrl(url: String): String {
        val last = url.substringAfterLast('/')
        return last.substringBefore('.')
    }

    /** 返回已签名的 query 串（含 wts、w_rid）。 */
    suspend fun signedQuery(params: Map<String, String>): String {
        val (imgKey, subKey) = wbiKeys()
        return Wbi.signedQuery(params, Wbi.mixinKey(imgKey, subKey))
    }

    /** 带签名的请求：把签名 query 原样拼到 path 后（不能再经 URL 编码器二次编码）。 */
    suspend fun sendSigned(
        path: String,
        params: Map<String, String>,
        referer: String? = null,
        base: String = API,
    ): JsonElement = withContext(Dispatchers.IO) {
        ensureWebCookies()
        val query = signedQuery(params)
        val request = Request.Builder()
            .url("$base$path?$query")
            .apply { referer?.let { header("Referer", it) } }
            .build()
        perform(request, path, false)
    }

    // MARK: - 扫码登录

    /** 轮询扫码状态。登录成功时服务端会下发 Cookie，由 CookieJar 吸收。 */
    suspend fun pollQrCode(key: String): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(buildUrl(PASSPORT, "/x/passport-login/web/qrcode/poll", mapOf("qrcode_key" to key)))
            .header("Referer", "$PASSPORT/login")
            .build()
        val response = try {
            noRedirectClient.newCall(request).execute()
        } catch (error: IOException) {
            throw BiliError.Transport(error.message ?: error::class.java.simpleName)
        }
        response.use {
            val text = it.body?.string() ?: ""
            val isRedirect = it.code == 301 || it.code == 302
            if (isRedirect && it.headers.values("Set-Cookie").isNotEmpty()) {
                return@withContext buildJsonObject {
                    put("code", 0)
                    put("data", buildJsonObject { put("code", 0) })
                }
            }
            runCatching { Json.parseToJsonElement(text).asObject() }.getOrNull()
                ?: throw BiliError.Decode("扫码轮询返回非 JSON")
        }
    }

    companion object {
        private fun sessionFile(context: Context): File {
            val current = File(context.noBackupFilesDir, "cookies.json")
            val legacy = File(context.filesDir, current.name)
            if (!current.exists() && legacy.exists() && !legacy.renameTo(current)) return legacy
            return current
        }

        const val API = "https://api.bilibili.com"
        const val PASSPORT = "https://passport.bilibili.com"
        const val MUSIC_RANK_PAGE = "https://www.bilibili.com/v/popular/rank/music"

        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/141.0.0.0 Safari/537.36"

        /** 供播放器拉取音视频流复用的请求头。 */
        val streamHeaders: Map<String, String> = mapOf(
            "Referer" to "https://www.bilibili.com",
            "Origin" to "https://www.bilibili.com",
            "User-Agent" to USER_AGENT,
        )

        private const val WBI_TTL = 6 * 60 * 60 * 1000L
        private const val COOKIE_BOOTSTRAP_TTL = 5 * 60 * 1000L
    }
}
