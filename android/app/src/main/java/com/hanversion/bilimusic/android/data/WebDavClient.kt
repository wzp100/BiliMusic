package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.model.Playlist
import com.hanversion.bilimusic.android.model.Tombstone
import com.hanversion.bilimusic.android.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

@Serializable
data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    /** 仅在内存中持有，配置文件不落明文密码。 */
    @Transient val password: String = "",
) {
    val isConfigured: Boolean
        get() = url.trim().isNotEmpty() && username.isNotEmpty() && password.isNotEmpty()

    /** 写入偏好文件时去掉密码字段。 */
    fun toStored(): StoredWebDavConfig = StoredWebDavConfig(url, username)

    companion object {
        fun fromStored(stored: StoredWebDavConfig, password: String): WebDavConfig =
            WebDavConfig(stored.url, stored.username, password)
    }
}

@Serializable
data class StoredWebDavConfig(val url: String = "", val username: String = "")

data class WebDavResult(
    val status: Int,
    val etag: String?,
    val content: String?,
)

sealed class WebDavError(message: String) : Exception(message) {
    data object NotConfigured : WebDavError("请先配置 WebDAV")
    data object InvalidUrl : WebDavError("WebDAV 地址无效，请填写包含 http:// 或 https:// 的地址")
    data object Authentication : WebDavError("认证失败：请检查账号、密码或应用密码")
    class Http(code: Int) : WebDavError("WebDAV 请求失败（HTTP $code）")
    class Transport(message: String) : WebDavError("无法连接 WebDAV：$message")
}

/**
 * 只负责 WebDAV 传输：Basic 认证、MKCOL、GET/PUT 与 ETag。
 * 资料库合并逻辑留在 [SyncController]，与 Electron / Apple 版保持同一协议。
 */
class WebDavClient(private val config: WebDavConfig) {

    /** 返回 null 表示连接正常，否则返回错误文案。 */
    suspend fun testConnection(): String? {
        if (!config.isConfigured) return WebDavError.NotConfigured.message
        val url = normalizedBaseUrl() ?: return WebDavError.InvalidUrl.message
        return try {
            val result = request(url, "PROPFIND", emptyMap(), null)
            when {
                result.status == 401 -> WebDavError.Authentication.message
                result.status in 200..399 -> null
                else -> WebDavError.Http(result.status).message
            }
        } catch (error: WebDavError) {
            error.message
        } catch (error: Exception) {
            error.message
        }
    }

    suspend fun getSyncFile(): WebDavResult {
        val url = fileUrl() ?: throw WebDavError.InvalidUrl
        return request(url, "GET", emptyMap(), null)
    }

    suspend fun putSyncFile(content: String, etag: String?): WebDavResult {
        val directory = directoryUrl() ?: throw WebDavError.InvalidUrl
        runCatching { request(directory, "MKCOL", emptyMap(), null) }
        val url = fileUrl() ?: throw WebDavError.InvalidUrl
        val headers = buildMap {
            put("Content-Type", "application/json; charset=utf-8")
            if (!etag.isNullOrEmpty()) put("If-Match", etag)
        }
        val body = content.toRequestBody(JSON_MEDIA_TYPE)
        return request(url, "PUT", headers, body)
    }

    private fun normalizedBaseUrl(): String? {
        var value = config.url.trim()
        if (!value.contains("://")) value = "https://$value"
        value = value.trimEnd('/')
        return value.toHttpUrlOrNull()?.toString()?.trimEnd('/')
    }

    private fun directoryUrl(): String? = normalizedBaseUrl()?.let { "$it/$SYNC_DIRECTORY/" }

    private fun fileUrl(): String? = directoryUrl()?.let { it + SYNC_FILE }

    private suspend fun request(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: okhttp3.RequestBody?,
    ): WebDavResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .method(method, body)
            .header("Authorization", authorization)
            .header("User-Agent", "BiliMusic/1.0")
            .header("Depth", "1")
            .apply { headers.forEach { (key, value) -> header(key, value) } }
            .build()
        val response = try {
            httpClient.newCall(request).execute()
        } catch (error: IOException) {
            throw WebDavError.Transport(error.message ?: error::class.java.simpleName)
        }
        response.use {
            if (it.code == 401) throw WebDavError.Authentication
            WebDavResult(
                status = it.code,
                etag = it.header("ETag"),
                content = it.body?.string(),
            )
        }
    }

    private val authorization: String
        get() {
            val raw = "${config.username}:${config.password}".toByteArray(Charsets.UTF_8)
            return "Basic " + Base64.getEncoder().encodeToString(raw)
        }

    companion object {
        const val SYNC_DIRECTORY = "bilimusic"
        const val SYNC_FILE = "sync.json"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val httpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

/** WebDAV 同步文件格式，与 Electron / Apple 版 `bilimusic/sync.json` 兼容。 */
@Serializable
data class SyncPayload(
    val app: String = "biliMusic",
    val type: String = "sync",
    val version: Int = 1,
    val deviceId: String = "",
    val syncedAt: String = "",
    val playlists: List<Playlist> = emptyList(),
    val playlistTombstones: List<Tombstone> = emptyList(),
    val favorites: List<Track> = emptyList(),
    val favoriteTombstones: List<Tombstone> = emptyList(),
)

enum class SyncDirection(val label: String) {
    BIDIRECTIONAL("双向合并"),
    UPLOAD("以本机覆盖云端"),
    DOWNLOAD("以云端覆盖本机"),
}

data class SyncState(
    val config: WebDavConfig = WebDavConfig(),
    val isSyncing: Boolean = false,
    val lastError: String? = null,
    val lastSync: String = "",
    val lastMessage: String? = null,
) {
    val isConfigured: Boolean get() = config.isConfigured
}
