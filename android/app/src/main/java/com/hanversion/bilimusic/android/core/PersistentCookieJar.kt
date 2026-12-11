package com.hanversion.bilimusic.android.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 持久化 Cookie。
 *
 * Apple 端依赖系统 Cookie 存储，原生 Android 没有对应能力，这里用应用私有目录下的
 * JSON 文件实现。扫码登录后的 SESSDATA / bili_jct 以及风控所需的 buvid3 / b_nut
 * 都会跨启动保留。
 */
@Serializable
private data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val expiresAt: Long,
    val secure: Boolean,
    val httpOnly: Boolean,
    val hostOnly: Boolean,
)

class PersistentCookieJar(private val file: File) : CookieJar {

    private val json = Json { ignoreUnknownKeys = true }
    private val cookies = ConcurrentHashMap<String, StoredCookie>()

    init {
        load()
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        var changed = false
        for (cookie in cookies) {
            val stored = cookie.toStored()
            val key = keyOf(stored)
            if (cookie.expiresAt <= System.currentTimeMillis()) {
                changed = this.cookies.remove(key) != null || changed
            } else {
                this.cookies[key] = stored
                changed = true
            }
        }
        if (changed) persist()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        return cookies.values
            .filter { it.expiresAt > now && it.matches(url) }
            .map { it.toCookie() }
    }

    /** 取任意域名下指定名称的 Cookie（登录态与 CSRF 读取用）。 */
    fun cookie(name: String): String? =
        cookies.values.firstOrNull { it.name == name && it.expiresAt > System.currentTimeMillis() }?.value

    /** 当前所有 Cookie 拼成的请求头。 */
    fun cookieHeader(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return ""
        return loadForRequest(parsed).joinToString("; ") { "${it.name}=${it.value}" }
    }

    /** 退出登录：清掉 bilibili.com 下的全部 Cookie。 */
    @Synchronized
    fun clear() {
        cookies.clear()
        persist()
    }

    @Synchronized
    fun clearLoginCookies() {
        val names = setOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "sid")
        val keys = cookies.entries.filter { it.value.name in names }.map { it.key }
        keys.forEach { cookies.remove(it) }
        persist()
    }

    private fun keyOf(cookie: StoredCookie): String = "${cookie.name};${cookie.domain};${cookie.path}"

    private fun StoredCookie.matches(url: HttpUrl): Boolean {
        if (secure && !url.isHttps) return false
        if (!domainMatches(url.host, domain, hostOnly)) return false
        return pathMatches(url.encodedPath, path)
    }

    private fun domainMatches(host: String, cookieDomain: String, hostOnly: Boolean): Boolean {
        val h = host.lowercase()
        val d = cookieDomain.lowercase()
        if (hostOnly) return h == d
        val bare = d.removePrefix(".")
        if (h == bare) return true
        return h.endsWith(".$bare")
    }

    private fun pathMatches(urlPath: String, cookiePath: String): Boolean {
        if (urlPath == cookiePath) return true
        if (!urlPath.startsWith(cookiePath)) return false
        return cookiePath.endsWith("/") || urlPath.getOrNull(cookiePath.length) == '/'
    }

    private fun Cookie.toStored(): StoredCookie = StoredCookie(
        name = name,
        value = value,
        domain = if (hostOnly) domain.lowercase() else "." + domain.removePrefix(".").lowercase(),
        path = path.ifEmpty { "/" },
        expiresAt = expiresAt,
        secure = secure,
        httpOnly = httpOnly,
        hostOnly = hostOnly,
    )

    private fun StoredCookie.toCookie(): Cookie = Cookie.Builder()
        .name(name)
        .value(value)
        .apply {
            // OkHttp 的 Cookie.Builder.domain 不接受前导点，这里传规范化后的主机名；
            // 是否只匹配该主机由 hostOnly 决定。
            if (hostOnly) hostOnlyDomain(domain) else domain(domain.removePrefix("."))
            path(path)
            expiresAt(expiresAt)
            if (secure) secure()
            if (httpOnly) httpOnly()
        }
        .build()

    @Synchronized
    private fun load() {
        if (!file.exists()) return
        runCatching {
            val list = json.decodeFromString<List<StoredCookie>>(file.readText())
            val now = System.currentTimeMillis()
            list.filter { it.expiresAt > now }.forEach { cookies[keyOf(it)] = it }
        }
    }

    @Synchronized
    private fun persist() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(cookies.values.toList()))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }
}
