package com.hanversion.bilimusic.android.data

import android.content.Context
import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.model.AppSettings
import com.hanversion.bilimusic.android.model.Playlist
import com.hanversion.bilimusic.android.model.Tombstone
import com.hanversion.bilimusic.android.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class PlaylistExport(
    val app: String = "biliMusic",
    val type: String = "playlists",
    val version: Int = 1,
    val exportedAt: String,
    val playlists: List<Playlist>,
)

enum class LibraryChangeKind { PLAYLISTS, FAVORITES, SETTINGS }

data class LibraryChange(val kind: LibraryChangeKind, val fromSync: Boolean)

/**
 * 本地资料库：最近播放、喜欢、歌单、设置与墓碑。
 *
 * 与 Electron 端 `src/utils/storage.ts`、Apple 端 `LibraryStore.swift` 语义一致：
 * 删除会留墓碑，供云同步区分「本端删除」与「本端从未有过」。
 * 数据量很小（几十首歌单、上千首曲目），用应用私有目录下的 JSON 文件保存即可，
 * 这样导入导出与 WebDAV 同步可以直接复用同一份序列化结果。
 */
@Singleton
class LibraryStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val dir = File(context.filesDir, "library")
    private val prefs = context.getSharedPreferences("bilimusic_meta", Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 写入串行执行，保证连续修改按顺序落盘。 */
    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val _recent = MutableStateFlow(read<List<Track>>(RECENT_KEY) ?: emptyList())
    val recent: StateFlow<List<Track>> = _recent.asStateFlow()

    private val _favorites = MutableStateFlow(read<List<Track>>(FAVORITES_KEY) ?: emptyList())
    val favorites: StateFlow<List<Track>> = _favorites.asStateFlow()

    private val _playlists = MutableStateFlow(read<List<Playlist>>(PLAYLISTS_KEY) ?: emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    private val _playlistTombstones =
        MutableStateFlow(read<List<Tombstone>>(PLAYLIST_TOMBSTONES_KEY) ?: emptyList())
    val playlistTombstones: StateFlow<List<Tombstone>> = _playlistTombstones.asStateFlow()

    private val _favoriteTombstones =
        MutableStateFlow(read<List<Tombstone>>(FAVORITE_TOMBSTONES_KEY) ?: emptyList())
    val favoriteTombstones: StateFlow<List<Tombstone>> = _favoriteTombstones.asStateFlow()

    private val _settings = MutableStateFlow(read<AppSettings>(SETTINGS_KEY) ?: AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _lastSync = MutableStateFlow(prefs.getString(LAST_SYNC_KEY, "") ?: "")
    val lastSync: StateFlow<String> = _lastSync.asStateFlow()

    private val _changes = MutableSharedFlow<LibraryChange>(extraBufferCapacity = 16)
    val changes: SharedFlow<LibraryChange> = _changes.asSharedFlow()

    val deviceId: String by lazy {
        prefs.getString(DEVICE_KEY, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(DEVICE_KEY, it).apply()
        }
    }

    fun now(): String = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

    // MARK: - 最近播放

    fun recentTracks(): List<Track> = _recent.value

    fun saveRecentTracks(tracks: List<Track>) {
        val value = tracks.take(RECENT_LIMIT)
        _recent.value = value
        persist(RECENT_KEY, value)
    }

    fun addRecentTrack(track: Track) {
        val next = buildList {
            add(track)
            _recent.value.filterTo(this) { it.id != track.id }
        }
        saveRecentTracks(next)
    }

    /** 解析后的曲目回写到最近播放，避免重复解析。 */
    fun replaceRecentTrack(track: Track) {
        val recent = _recent.value
        val index = recent.indexOfFirst { it.id == track.id }
        if (index < 0) return
        saveRecentTracks(recent.toMutableList().apply { this[index] = track })
    }

    // MARK: - 喜欢

    fun favoriteTracks(): List<Track> = _favorites.value

    fun saveFavoriteTracks(tracks: List<Track>, fromSync: Boolean = false) {
        _favorites.value = tracks
        persist(FAVORITES_KEY, tracks)
        _changes.tryEmit(LibraryChange(LibraryChangeKind.FAVORITES, fromSync))
    }

    fun toggleFavorite(track: Track) {
        val favorites = _favorites.value.toMutableList()
        val index = favorites.indexOfFirst { it.id == track.id }
        if (index >= 0) {
            favorites.removeAt(index)
            addTombstone(FAVORITE_TOMBSTONES_KEY, _favoriteTombstones, track.id)
        } else {
            favorites.add(
                0,
                track.copy(isLiked = true, likedAt = now()),
            )
            removeTombstone(FAVORITE_TOMBSTONES_KEY, _favoriteTombstones, track.id)
        }
        saveFavoriteTracks(favorites)
    }

    fun removeFavorite(id: String) {
        val favorites = _favorites.value.filterNot { it.id == id }
        addTombstone(FAVORITE_TOMBSTONES_KEY, _favoriteTombstones, id)
        saveFavoriteTracks(favorites)
    }

    fun isFavorite(id: String): Boolean = _favorites.value.any { it.id == id }

    // MARK: - 歌单

    fun playlists(): List<Playlist> = _playlists.value

    fun savePlaylists(playlists: List<Playlist>, fromSync: Boolean = false) {
        _playlists.value = playlists
        persist(PLAYLISTS_KEY, playlists)
        _changes.tryEmit(LibraryChange(LibraryChangeKind.PLAYLISTS, fromSync))
    }

    fun createPlaylist(name: String, description: String = "", coverUrl: String = ""): Playlist {
        val timestamp = now()
        val playlist = Playlist(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            description = description.trim(),
            coverUrl = coverUrl.trim(),
            tracks = emptyList(),
            createdAt = timestamp,
            updatedAt = timestamp,
        )
        savePlaylists(listOf(playlist) + _playlists.value)
        return playlist
    }

    fun playlist(id: String): Playlist? = _playlists.value.firstOrNull { it.id == id }

    fun updatePlaylist(playlist: Playlist) {
        val updated = playlist.copy(updatedAt = now())
        savePlaylists(_playlists.value.map { if (it.id == playlist.id) updated else it })
    }

    fun deletePlaylist(id: String) {
        addTombstone(PLAYLIST_TOMBSTONES_KEY, _playlistTombstones, id)
        savePlaylists(_playlists.value.filterNot { it.id == id })
    }

    /** 同一 bvid 视为重复，避免多 P 曲目把同一稿件灌满歌单。 */
    fun addTracks(tracks: List<Track>, playlistId: String): Playlist? {
        if (tracks.isEmpty()) return playlist(playlistId)
        var updated: Playlist? = null
        val all = _playlists.value.map { playlist ->
            if (playlist.id != playlistId) return@map playlist
            val existingIds = playlist.tracks.mapTo(HashSet()) { it.id }
            val existingBvids = playlist.tracks.mapNotNullTo(HashSet()) { it.bvid.takeIf(String::isNotEmpty) }
            val next = playlist.tracks.toMutableList()
            for (track in tracks) {
                if (track.id in existingIds) continue
                if (track.bvid.isNotEmpty() && track.bvid in existingBvids) continue
                next.add(track)
                existingIds.add(track.id)
                if (track.bvid.isNotEmpty()) existingBvids.add(track.bvid)
            }
            val result = playlist.copy(
                tracks = next,
                coverUrl = playlist.coverUrl.ifEmpty { next.firstOrNull()?.coverUrl ?: "" },
                updatedAt = now(),
            )
            updated = result
            result
        }
        if (updated != null) savePlaylists(all)
        return updated
    }

    fun addTrack(track: Track, playlistId: String): Playlist? =
        addTracks(listOf(track), playlistId)

    fun removeTracks(trackIds: List<String>, playlistId: String): Playlist? {
        val ids = trackIds.toSet()
        if (ids.isEmpty()) return playlist(playlistId)
        var updated: Playlist? = null
        val all = _playlists.value.map { playlist ->
            if (playlist.id != playlistId) return@map playlist
            val result = playlist.copy(
                tracks = playlist.tracks.filterNot { it.id in ids },
                updatedAt = now(),
            )
            updated = result
            result
        }
        if (updated != null) savePlaylists(all)
        return updated
    }

    // MARK: - 导入 / 导出

    fun exportPlaylists(): PlaylistExport =
        PlaylistExport(exportedAt = now(), playlists = _playlists.value)

    fun exportPlaylistsJson(): String = json.encodeToString(exportPlaylists())

    /** 导入歌单：重名追加「导入」后缀，id 冲突则重新生成。 */
    fun importPlaylists(text: String): Pair<Int, Int> {
        val incoming = runCatching { json.decodeFromString<List<Playlist>>(text) }.getOrNull()
            ?: runCatching { json.decodeFromString<PlaylistExport>(text).playlists }.getOrNull()
            ?: throw BiliError.Decode("文件中没有找到歌单列表")

        val timestamp = now()
        val existing = _playlists.value
        val existingIds = existing.mapTo(HashSet()) { it.id }
        val existingNames = existing.mapTo(HashSet()) { it.name.trim() }

        val imported = mutableListOf<Playlist>()
        var skipped = 0
        for (item in incoming) {
            val name = item.name.trim()
            if (name.isEmpty()) {
                skipped += 1
                continue
            }
            var playlist = item
            if (playlist.id in existingIds) playlist = playlist.copy(id = UUID.randomUUID().toString())
            existingIds.add(playlist.id)

            if (name in existingNames) playlist = playlist.copy(name = "$name 导入")
            existingNames.add(playlist.name)
            playlist = playlist.copy(
                createdAt = playlist.createdAt.ifEmpty { timestamp },
                updatedAt = timestamp,
                coverUrl = playlist.coverUrl.ifEmpty { playlist.tracks.firstOrNull()?.coverUrl ?: "" },
            )
            imported.add(playlist)
        }
        if (imported.isNotEmpty()) savePlaylists(imported + existing)
        return imported.size to skipped
    }

    // MARK: - 设置

    fun settings(): AppSettings = _settings.value

    fun saveSettings(settings: AppSettings) {
        _settings.value = settings
        persist(SETTINGS_KEY, settings)
        _changes.tryEmit(LibraryChange(LibraryChangeKind.SETTINGS, false))
    }

    fun updateSettings(patch: (AppSettings) -> AppSettings) {
        saveSettings(patch(_settings.value))
    }

    // MARK: - 同步

    /** 供 WebDAV 合并批量落盘，避免同步过程重复触发自动同步。 */
    fun saveMergedLibrary(
        playlists: List<Playlist>,
        favorites: List<Track>,
        playlistTombstones: List<Tombstone>,
        favoriteTombstones: List<Tombstone>,
    ) {
        _playlists.value = playlists
        _favorites.value = favorites
        _playlistTombstones.value = playlistTombstones
        _favoriteTombstones.value = favoriteTombstones
        persist(PLAYLISTS_KEY, playlists)
        persist(FAVORITES_KEY, favorites)
        persist(PLAYLIST_TOMBSTONES_KEY, playlistTombstones)
        persist(FAVORITE_TOMBSTONES_KEY, favoriteTombstones)
        _changes.tryEmit(LibraryChange(LibraryChangeKind.PLAYLISTS, true))
        _changes.tryEmit(LibraryChange(LibraryChangeKind.FAVORITES, true))
    }

    fun setLastSync(value: String) {
        _lastSync.value = value
        prefs.edit().putString(LAST_SYNC_KEY, value).apply()
    }

    // MARK: - 墓碑

    fun savePlaylistTombstones(list: List<Tombstone>) {
        _playlistTombstones.value = list
        persist(PLAYLIST_TOMBSTONES_KEY, list)
    }

    fun saveFavoriteTombstones(list: List<Tombstone>) {
        _favoriteTombstones.value = list
        persist(FAVORITE_TOMBSTONES_KEY, list)
    }

    private fun addTombstone(key: String, flow: MutableStateFlow<List<Tombstone>>, id: String) {
        val list = flow.value.filterNot { it.id == id } + Tombstone(id, now())
        flow.value = list
        persist(key, list)
    }

    private fun removeTombstone(key: String, flow: MutableStateFlow<List<Tombstone>>, id: String) {
        val list = flow.value.filterNot { it.id == id }
        flow.value = list
        persist(key, list)
    }

    // MARK: - 存储

    private inline fun <reified T> read(key: String): T? {
        val file = File(dir, "$key.json")
        if (!file.exists()) return null
        return runCatching { json.decodeFromString<T>(file.readText()) }.getOrNull()
    }

    private inline fun <reified T> persist(key: String, value: T) {
        val text = runCatching { json.encodeToString(value) }.getOrNull() ?: return
        writeScope.launch {
            runCatching {
                dir.mkdirs()
                val target = File(dir, "$key.json")
                val tmp = File(dir, "$key.json.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(target)) {
                    target.writeText(text)
                    tmp.delete()
                }
            }
        }
    }

    companion object {
        private const val RECENT_KEY = "bilimusic_recent"
        private const val FAVORITES_KEY = "bilimusic_favorites"
        private const val PLAYLISTS_KEY = "bilimusic_playlists"
        private const val PLAYLIST_TOMBSTONES_KEY = "bilimusic_playlists_deleted"
        private const val FAVORITE_TOMBSTONES_KEY = "bilimusic_favorites_deleted"
        private const val SETTINGS_KEY = "bilimusic_settings"
        private const val DEVICE_KEY = "bilimusic_device_id"
        private const val LAST_SYNC_KEY = "bilimusic_last_sync"
        private const val RECENT_LIMIT = 50
    }
}

/**
 * 云同步合并逻辑：按 id 取版本较新者，墓碑晚于版本则删除胜出。
 * ISO 8601 字符串可直接按字典序比较时间先后。
 */
object SyncMerge {
    data class MergeResult<T>(val items: List<T>, val tombstones: List<Tombstone>)

    fun mergeTombstones(lhs: List<Tombstone>, rhs: List<Tombstone>): List<Tombstone> {
        val latest = HashMap<String, String>()
        for (tombstone in lhs + rhs) {
            val existing = latest[tombstone.id]
            if (existing != null && existing >= tombstone.deletedAt) continue
            latest[tombstone.id] = tombstone.deletedAt
        }
        return latest.map { Tombstone(it.key, it.value) }
    }

    fun <T> merge(
        local: List<T>,
        remote: List<T>,
        localTombstones: List<Tombstone>,
        remoteTombstones: List<Tombstone>,
        id: (T) -> String,
        version: (T) -> String,
    ): MergeResult<T> {
        val tombstones = mergeTombstones(localTombstones, remoteTombstones)
        val tombstoneById = tombstones.associate { it.id to it.deletedAt }

        val byId = LinkedHashMap<String, T>()
        for (item in local + remote) {
            val key = id(item)
            val existing = byId[key]
            if (existing != null && version(existing) >= version(item)) continue
            byId[key] = item
        }

        val items = mutableListOf<T>()
        val surviving = HashSet<String>()
        val consumed = HashSet<String>()
        for ((key, item) in byId) {
            val deletedAt = tombstoneById[key]
            if (deletedAt != null && deletedAt >= version(item)) {
                consumed.add(key)
                continue
            }
            items.add(item)
            surviving.add(key)
        }
        // 墓碑完成一次合并使命后即可剪除；否则过期墓碑会永远留在同步文件中。
        return MergeResult(items, tombstones.filter { it.id !in surviving && it.id !in consumed })
    }
}
