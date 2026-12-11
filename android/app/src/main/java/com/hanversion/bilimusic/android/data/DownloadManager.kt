package com.hanversion.bilimusic.android.data

import android.content.Context
import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.core.BiliSession
import com.hanversion.bilimusic.android.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

@Serializable
data class OfflineTrack(
    val track: Track,
    val fileName: String,
    val fileSize: Long,
    val downloadedAt: String,
    val audioMimeType: String,
) {
    val id: String get() = track.id
}

sealed class DownloadState {
    data object Queued : DownloadState()
    data class Downloading(val progress: Float) : DownloadState()
    data class Failed(val message: String) : DownloadState()
}

/**
 * 可恢复的离线音频缓存。
 *
 * 文件先写入临时文件，校验成功后才以原子方式移入下载目录并登记索引。
 * 索引只保存相对文件名，因此下载目录变化后不会出现失效的绝对路径。
 * 播放时由 [com.hanversion.bilimusic.android.player.TrackResolver] 优先读取本地文件。
 */
@Singleton
class DownloadManager @Inject constructor(
    @ApplicationContext context: Context,
    private val api: BiliApi,
    private val library: LibraryStore,
    private val session: BiliSession,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val indexFile = File(appContext.filesDir, "downloads_index.json")
    private val jobs = ConcurrentHashMap<String, Job>()

    private val _items = MutableStateFlow(loadIndex())
    val items: StateFlow<List<OfflineTrack>> = _items.asStateFlow()

    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states.asStateFlow()

    private val _pendingTracks = MutableStateFlow<Map<String, Track>>(emptyMap())
    val pendingTracks: StateFlow<Map<String, Track>> = _pendingTracks.asStateFlow()

    init {
        removeMissingFiles()
    }

    /** 默认下载到应用专属外部目录，无需任何存储权限。 */
    val directory: File
        get() = library.settings().downloadDir.takeIf { it.isNotEmpty() }?.let(::File)
            ?: appContext.getExternalFilesDir("downloads")
            ?: File(appContext.filesDir, "downloads")

    val totalBytes: Long get() = _items.value.sumOf { it.fileSize }

    val isDownloading: Boolean get() = _pendingTracks.value.isNotEmpty()

    fun localFile(track: Track): File? {
        val item = _items.value.firstOrNull { it.track.id == track.id } ?: return null
        return File(directory, item.fileName).takeIf { it.exists() }
    }

    fun isDownloaded(track: Track): Boolean = localFile(track) != null

    fun offlineMimeType(track: Track): String? =
        _items.value.firstOrNull { it.track.id == track.id }?.audioMimeType

    fun stateFor(track: Track): DownloadState? = _states.value[track.id]

    fun download(track: Track) {
        if (jobs.containsKey(track.id) || isDownloaded(track)) return
        _pendingTracks.update { it + (track.id to track) }
        _states.update { it + (track.id to DownloadState.Queued) }
        jobs[track.id] = scope.launch {
            try {
                performDownload(track)
                _states.update { it - track.id }
                _pendingTracks.update { it - track.id }
            } catch (error: CancellationException) {
                _states.update { it - track.id }
                _pendingTracks.update { it - track.id }
            } catch (error: Exception) {
                _states.update { it + (track.id to DownloadState.Failed(error.message ?: "下载失败")) }
            } finally {
                jobs.remove(track.id)
            }
        }
    }

    fun retry(track: Track) {
        _states.update { it - track.id }
        _pendingTracks.update { it - track.id }
        download(track)
    }

    fun retryFailed() {
        val failed = _pendingTracks.value.filter { (id, _) -> _states.value[id] is DownloadState.Failed }
        failed.values.forEach { retry(it) }
    }

    fun cancel(track: Track) {
        jobs.remove(track.id)?.cancel()
        _states.update { it - track.id }
        _pendingTracks.update { it - track.id }
    }

    fun remove(track: Track) {
        cancel(track)
        val item = _items.value.firstOrNull { it.track.id == track.id } ?: return
        runCatching { File(directory, item.fileName).delete() }
        _items.update { list -> list.filterNot { it.track.id == track.id } }
        saveIndex()
    }

    fun removeAll() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _items.value.forEach { item ->
            runCatching { File(directory, item.fileName).delete() }
        }
        _items.value = emptyList()
        _states.value = emptyMap()
        _pendingTracks.value = emptyMap()
        saveIndex()
    }

    private suspend fun performDownload(track: Track) {
        var resolved = track.copy(audioMimeType = null)
        try {
            val source = api.extractAudio(
                trackId = track.id,
                bvid = track.playableBvid,
                aid = track.aid,
                cid = track.cid,
                quality = library.settings().downloadQuality,
            )
            resolved = resolved.copy(
                audioUrl = source.audioUrl,
                audioMimeType = source.audioMimeType,
                duration = if (resolved.duration == 0.0) source.duration else resolved.duration,
                cid = resolved.cid ?: source.cid.takeIf { it > 0 }?.toString(),
                aid = resolved.aid ?: source.aid.takeIf { it > 0 }?.toString(),
            )
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (resolved.audioUrl.isNullOrEmpty()) throw error
        }

        val audioUrl = resolved.audioUrl?.takeIf { it.isNotEmpty() }
            ?: throw BiliError.Unsupported("没有可下载的音频地址")
        val dir = directory.apply { mkdirs() }
        val fileName = fileNameFor(resolved)
        val destination = File(dir, fileName)
        val temporary = File(dir, ".$fileName.${UUID.randomUUID()}.part")
        temporary.delete()

        val request = Request.Builder()
            .url(audioUrl)
            .apply { BiliSession.streamHeaders.forEach { (key, value) -> header(key, value) } }
            .header("Accept", "audio/mp4, audio/*;q=0.9, */*;q=0.8")
            .build()

        var size = 0L
        session.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw BiliError.Transport("下载失败（HTTP ${response.code}）")
            val body = response.body ?: throw BiliError.Transport("下载响应为空")
            val total = body.contentLength()
            body.byteStream().use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        size += read
                        if (total > 0) {
                            val progress = min(1f, size.toFloat() / total.toFloat())
                            _states.update { it + (track.id to DownloadState.Downloading(progress)) }
                        }
                    }
                }
            }
        }
        if (size <= 1024) {
            temporary.delete()
            throw BiliError.Transport("下载内容为空或已失效")
        }

        val item = OfflineTrack(
            track = resolved,
            fileName = fileName,
            fileSize = size,
            downloadedAt = library.now(),
            audioMimeType = resolved.audioMimeType ?: "audio/mp4",
        )
        destination.delete()
        if (!temporary.renameTo(destination)) {
            temporary.copyTo(destination, overwrite = true)
            temporary.delete()
        }
        _items.update { current -> listOf(item) + current.filterNot { it.track.id == track.id } }
        saveIndex()
    }

    private fun loadIndex(): List<OfflineTrack> {
        if (!indexFile.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<OfflineTrack>>(indexFile.readText()) }
            .getOrDefault(emptyList())
    }

    private fun saveIndex() {
        runCatching {
            indexFile.parentFile?.mkdirs()
            val tmp = File(indexFile.parentFile, "${indexFile.name}.tmp")
            tmp.writeText(json.encodeToString(_items.value))
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    private fun removeMissingFiles() {
        val dir = directory
        val missing = _items.value.filter { !File(dir, it.fileName).exists() }
        if (missing.isNotEmpty()) {
            val ids = missing.mapTo(HashSet()) { it.id }
            _items.update { list -> list.filterNot { it.id in ids } }
            saveIndex()
        }
    }

    private fun fileNameFor(track: Track): String {
        val safeId = track.id.replace("/", "_").replace(":", "_")
        val hint = "${track.audioUrl.orEmpty().lowercase()} ${track.audioMimeType.orEmpty().lowercase()}"
        val ext = when {
            hint.contains("mpeg") || hint.contains(".mp3") -> "mp3"
            hint.contains("flac") -> "flac"
            else -> "m4a"
        }
        return "$safeId.$ext"
    }
}
