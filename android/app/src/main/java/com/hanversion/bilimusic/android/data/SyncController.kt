package com.hanversion.bilimusic.android.data

import android.content.Context
import com.hanversion.bilimusic.android.model.Playlist
import com.hanversion.bilimusic.android.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * WebDAV 资料库同步。传输（[WebDavClient]）与合并（[SyncMerge]）分开，便于测试和复用。
 */
@Singleton
class SyncController @Inject constructor(
    @ApplicationContext context: Context,
    private val library: LibraryStore,
    private val credentials: CredentialsStore,
) {
    private val prefs = context.getSharedPreferences("bilimusic_webdav", Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()

    private val _state = MutableStateFlow(SyncState(lastSync = library.lastSync.value))
    val state: StateFlow<SyncState> = _state.asStateFlow()

    private var debounceJob: Job? = null
    private var periodicJob: Job? = null

    init {
        loadConfig()
        scope.launch {
            library.changes.collect { change ->
                when (change.kind) {
                    LibraryChangeKind.PLAYLISTS, LibraryChangeKind.FAVORITES ->
                        if (!change.fromSync) scheduleAutoSync()
                    LibraryChangeKind.SETTINGS -> refreshAutoSync()
                }
            }
        }
    }

    val isConfigured: Boolean get() = _state.value.isConfigured

    /** 返回需要提示给用户的非致命问题；空密码沿用已保存的旧密码。 */
    fun saveConfig(next: WebDavConfig): String? {
        var value = next.copy(
            url = next.url.trim(),
            username = next.username.trim(),
        )
        if (value.password.isEmpty()) {
            val existing = _state.value.config.password
            value = value.copy(
                password = existing.ifEmpty { credentials.read() ?: "" },
            )
        }
        prefs.edit().putString(CONFIG_KEY, json.encodeToString(value.toStored())).apply()
        val credentialSaved =
            value.password.isEmpty() || credentials.save(value.password)
        _state.update { it.copy(config = value, lastError = null) }
        refreshAutoSync()
        return if (credentialSaved) null else "配置已保存，但密码写入安全存储失败；重启后需重新输入"
    }

    fun clearConfig() {
        prefs.edit().remove(CONFIG_KEY).apply()
        credentials.delete()
        _state.update { it.copy(config = WebDavConfig(), lastError = null, lastMessage = null) }
        debounceJob?.cancel()
        periodicJob?.cancel()
    }

    suspend fun testConnection(draft: WebDavConfig? = null): String? =
        WebDavClient(draft ?: _state.value.config).testConnection()

    /** 返回 null 表示成功，否则返回错误文案。 */
    suspend fun sync(direction: SyncDirection = SyncDirection.BIDIRECTIONAL): String? = mutex.withLock {
        val config = _state.value.config
        if (!config.isConfigured) {
            val message = WebDavError.NotConfigured.message ?: "请先配置 WebDAV"
            _state.update { it.copy(lastError = message) }
            return@withLock message
        }
        _state.update { it.copy(isSyncing = true, lastError = null, lastMessage = null) }
        val client = WebDavClient(config)
        try {
            when (direction) {
                SyncDirection.BIDIRECTIONAL -> mergeWithRemote(client)
                SyncDirection.UPLOAD -> uploadLocal(client)
                SyncDirection.DOWNLOAD -> replaceLocalWithRemote(client)
            }
            val timestamp = library.now()
            library.setLastSync(timestamp)
            val message = when (direction) {
                SyncDirection.BIDIRECTIONAL -> "同步完成"
                SyncDirection.UPLOAD -> "已上传到云端"
                SyncDirection.DOWNLOAD -> "已从云端覆盖本地"
            }
            _state.update {
                it.copy(isSyncing = false, lastSync = timestamp, lastMessage = message, lastError = null)
            }
            null
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val message = error.message ?: "同步失败"
            _state.update { it.copy(isSyncing = false, lastError = message) }
            message
        }
    }

    suspend fun run(direction: SyncDirection): String =
        sync(direction) ?: _state.value.lastMessage ?: "同步完成"

    private suspend fun mergeWithRemote(client: WebDavClient) {
        repeat(3) {
            val remoteResult = client.getSyncFile()
            if (remoteResult.status == 401) throw WebDavError.Authentication
            if (remoteResult.status != 404 && remoteResult.status !in 200..299) {
                throw WebDavError.Http(remoteResult.status)
            }
            val remote = parsePayload(remoteResult.content)

            val playlistMerge = SyncMerge.merge(
                local = library.playlists(),
                remote = remote?.playlists ?: emptyList(),
                localTombstones = library.playlistTombstones.value,
                remoteTombstones = remote?.playlistTombstones ?: emptyList(),
                id = Playlist::id,
                version = Playlist::updatedAt,
            )
            val favoriteMerge = SyncMerge.merge(
                local = library.favoriteTracks(),
                remote = remote?.favorites ?: emptyList(),
                localTombstones = library.favoriteTombstones.value,
                remoteTombstones = remote?.favoriteTombstones ?: emptyList(),
                id = Track::id,
                version = { it.likedAt ?: EPOCH },
            )

            library.saveMergedLibrary(
                playlists = playlistMerge.items,
                favorites = favoriteMerge.items,
                playlistTombstones = playlistMerge.tombstones,
                favoriteTombstones = favoriteMerge.tombstones,
            )

            val payload = SyncPayload(
                deviceId = library.deviceId,
                syncedAt = library.now(),
                playlists = playlistMerge.items,
                playlistTombstones = playlistMerge.tombstones,
                favorites = favoriteMerge.items,
                favoriteTombstones = favoriteMerge.tombstones,
            )
            val put = client.putSyncFile(encode(payload), etag = remoteResult.etag)
            if (put.status == 412) return@repeat
            if (put.status == 401) throw WebDavError.Authentication
            if (put.status !in 200..299) throw WebDavError.Http(put.status)
            return
        }
        throw WebDavError.Transport("云端持续发生并发修改，请稍后重试")
    }

    private suspend fun uploadLocal(client: WebDavClient) {
        val payload = SyncPayload(
            deviceId = library.deviceId,
            syncedAt = library.now(),
            playlists = library.playlists(),
            playlistTombstones = library.playlistTombstones.value,
            favorites = library.favoriteTracks(),
            favoriteTombstones = library.favoriteTombstones.value,
        )
        val result = client.putSyncFile(encode(payload), etag = null)
        if (result.status !in 200..299) throw WebDavError.Http(result.status)
    }

    private suspend fun replaceLocalWithRemote(client: WebDavClient) {
        val result = client.getSyncFile()
        if (result.status == 401) throw WebDavError.Authentication
        val remote = parsePayload(result.content)
            ?: throw WebDavError.Transport("云端暂无同步数据")
        library.saveMergedLibrary(
            playlists = remote.playlists,
            favorites = remote.favorites,
            playlistTombstones = remote.playlistTombstones,
            favoriteTombstones = remote.favoriteTombstones,
        )
    }

    private fun parsePayload(content: String?): SyncPayload? {
        if (content.isNullOrEmpty()) return null
        val payload = runCatching { json.decodeFromString<SyncPayload>(content) }.getOrNull()
            ?: throw WebDavError.Transport("云端同步文件解析失败")
        if (payload.type != "sync") throw WebDavError.Transport("云端文件不是 BiliMusic 同步数据")
        return payload
    }

    private fun encode(payload: SyncPayload): String = json.encodeToString(payload)

    private fun loadConfig() {
        val raw = prefs.getString(CONFIG_KEY, null) ?: return
        val stored = runCatching { json.decodeFromString<StoredWebDavConfig>(raw) }.getOrNull() ?: return
        _state.update {
            it.copy(config = WebDavConfig.fromStored(stored, credentials.read() ?: ""))
        }
    }

    private fun scheduleAutoSync() {
        debounceJob?.cancel()
        if (!isConfigured || !library.settings().autoSync || _state.value.isSyncing) return
        debounceJob = scope.launch {
            delay(AUTO_SYNC_DEBOUNCE)
            sync(SyncDirection.BIDIRECTIONAL)
        }
    }

    private fun refreshAutoSync() {
        debounceJob?.cancel()
        periodicJob?.cancel()
        periodicJob = null
        if (!isConfigured || !library.settings().autoSync) return

        periodicJob = scope.launch {
            while (isActive) {
                delay(AUTO_SYNC_INTERVAL)
                if (!isConfigured || !library.settings().autoSync || _state.value.isSyncing) continue
                sync(SyncDirection.BIDIRECTIONAL)
            }
        }
        scheduleAutoSync()
    }

    private companion object {
        const val CONFIG_KEY = "bilimusic_webdav_config"
        const val EPOCH = "1970-01-01T00:00:00.000Z"
        const val AUTO_SYNC_DEBOUNCE = 4_000L
        const val AUTO_SYNC_INTERVAL = 15 * 60 * 1000L
    }
}
