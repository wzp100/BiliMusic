package com.hanversion.bilimusic.android.player

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.DownloadManager
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.model.PersistedPlayerState
import com.hanversion.bilimusic.android.model.RepeatMode
import com.hanversion.bilimusic.android.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class TrackPlayback(val trackId: String?, val isPlaying: Boolean)

data class PlayerState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val progressMs: Long = 0,
    val durationMs: Long = 0,
    val repeatMode: RepeatMode = RepeatMode.NONE,
    val isShuffled: Boolean = false,
    val error: String? = null,
    val isConnected: Boolean = false,
    val volume: Float = 1f,
) {
    val trackPlayback get() = TrackPlayback(currentTrack?.id, isPlaying)
    val knownDurationMs: Long
        get() = durationMs.takeIf { it > 0 } ?: ((currentTrack?.duration ?: 0.0) * 1000).toLong().coerceAtLeast(0)
}

/**
 * 播放状态机：队列、随机、循环、收藏、音源回写与持久化。
 * 对应 Electron 端 `PlayerContext` 与 Apple 端 `PlayerController`。
 *
 * 逻辑队列以这里为准，连接上 [PlaybackService] 后再把每次变更镜像到 MediaController。
 * 首次播放前不连接服务，因此冷启动恢复队列不会触发任何网络请求。
 */
@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val library: LibraryStore,
    private val downloads: DownloadManager,
    private val resolver: TrackResolver,
    private val api: BiliApi,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, error -> Log.e(TAG, "player coroutine failed", error) },
    )
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val stateFile = File(context.filesDir, "player_state.json")
    private val stateWrites = Dispatchers.IO.limitedParallelism(1)

    private var controller: MediaController? = null
    private var connecting: Deferred<MediaController>? = null
    private var needsPush = true
    private val enrichedIds: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    private val _state = MutableStateFlow(restore())
    val state: StateFlow<PlayerState> = _state.asStateFlow()
    val trackPlayback = state.map { it.trackPlayback }
        .stateIn(scope, SharingStarted.Eagerly, state.value.trackPlayback)

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val c = controller ?: return
            val index = c.currentMediaItemIndex
            val track = _state.value.queue.getOrNull(index) ?: return
            _state.update {
                it.copy(
                    currentIndex = index,
                    currentTrack = track,
                    progressMs = c.currentPosition.coerceAtLeast(0),
                    durationMs = c.duration.coerceAtLeast(0),
                    error = null,
                )
            }
            library.addRecentTrack(track)
            persist()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            persist()
        }

        override fun onVolumeChanged(volume: Float) {
            _state.update { it.copy(volume = volume) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _state.update { it.copy(isLoading = playbackState == Player.STATE_BUFFERING) }
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update {
                it.copy(
                    isLoading = false,
                    isPlaying = false,
                    error = error.cause?.message ?: error.message ?: "播放失败",
                )
            }
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            if (error == null) _state.update { it.copy(error = null) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _state.update { it.copy(repeatMode = repeatMode.toRepeatMode()) }
            persist()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _state.update { it.copy(isShuffled = shuffleModeEnabled) }
            persist()
        }
    }

    init {
        scope.launch {
            while (isActive) {
                delay(PROGRESS_INTERVAL)
                val c = controller?.takeIf { it.isConnected } ?: continue
                val duration = c.duration
                _state.update {
                    it.copy(
                        progressMs = c.currentPosition.coerceAtLeast(0),
                        durationMs = if (duration > 0) duration else it.durationMs,
                    )
                }
            }
        }
        scope.launch { observeResolved() }
    }

    // MARK: - 播放入口

    /**
     * 播放列表中的某一首。
     * 多 P 视频会把全部选集作为专辑队列加载，并从点击的那一集开始。
     */
    fun play(track: Track) {
        Log.i(TAG, "play: ${track.id}")
        scope.launch {
            val tracks = if (track.cid.isNullOrEmpty() && track.bvid.isNotEmpty()) {
                runCatching { api.pageTracks(track) }.getOrDefault(listOf(track))
            } else {
                listOf(track)
            }
            if (tracks.size > 1) {
                val page = track.pageNumber
                val index = tracks.indexOfFirst { if (page != null) it.pageNumber == page else it.id == track.id }
                if (page != null && index < 0) {
                    showToast("找不到对应分集")
                    return@launch
                }
                playAll(tracks, index.coerceAtLeast(0))
            } else {
                playNow(track)
            }
        }
    }

    /** 以整张列表为队列并从头播放。 */
    fun playAll(tracks: List<Track>, startAt: Int = 0) {
        if (tracks.isEmpty()) return
        Log.i(TAG, "playAll: ${tracks.size} tracks")
        scope.launch {
            val c = requireController()
            needsPush = false
            val index = startAt.coerceIn(0, tracks.lastIndex)
            _state.update {
                it.copy(queue = tracks, currentIndex = index, currentTrack = tracks[index], error = null)
            }
            c.setMediaItems(tracks.map(::toMediaItem), index, 0L)
            c.repeatMode = _state.value.repeatMode.toPlayerValue()
            c.shuffleModeEnabled = _state.value.isShuffled
            prepareSelection(c, tracks[index])
        }
    }

    /** 立即播放单曲；不在队列里则追加到队尾并跳转过去。 */
    fun playNow(track: Track) {
        scope.launch {
            val c = requireController()
            pushRestored(c)
            val queue = _state.value.queue.toMutableList()
            var index = queue.indexOfFirst { it.id == track.id }
            if (index < 0) {
                queue.add(track)
                index = queue.size - 1
                _state.update { it.copy(queue = queue) }
                c.addMediaItem(index, toMediaItem(track))
            }
            c.seekTo(index, 0L)
            _state.update { it.copy(currentIndex = index, currentTrack = queue[index], error = null) }
            prepareSelection(c, queue[index])
        }
    }

    fun playFromQueue(index: Int) {
        scope.launch {
            val c = requireController()
            pushRestored(c)
            val queue = _state.value.queue
            if (index !in queue.indices) return@launch
            c.seekTo(index, 0L)
            _state.update { it.copy(currentIndex = index, currentTrack = queue[index], error = null) }
            prepareSelection(c, queue[index])
        }
    }

    fun addToQueue(track: Track) {
        scope.launch {
            if (_state.value.queue.any { it.id == track.id }) {
                showToast("已在播放队列中")
                return@launch
            }
            val c = requireController()
            pushRestored(c)
            val queue = _state.value.queue + track
            _state.update { it.copy(queue = queue) }
            c.addMediaItem(queue.size - 1, toMediaItem(track))
            showToast("已加入播放队列")
            persist()
        }
    }

    fun addTracksToQueue(tracks: List<Track>) {
        scope.launch {
            val known = _state.value.queue.mapTo(HashSet()) { it.id }
            val added = tracks.filter { known.add(it.id) }
            if (added.isEmpty()) return@launch
            val c = requireController()
            pushRestored(c)
            val queue = _state.value.queue + added
            _state.update { it.copy(queue = queue) }
            c.addMediaItems(queue.size - added.size, added.map(::toMediaItem))
            showToast("已加入 ${added.size} 首")
            persist()
        }
    }

    fun playNext(track: Track) {
        scope.launch {
            val c = requireController()
            pushRestored(c)
            val queue = _state.value.queue.toMutableList()
            var currentIndex = _state.value.currentIndex
            val existing = queue.indexOfFirst { it.id == track.id }
            if (existing >= 0) {
                queue.removeAt(existing)
                c.removeMediaItem(existing)
                if (currentIndex > existing) currentIndex -= 1
            }
            val insertAt = if (queue.isEmpty()) 0 else (currentIndex + 1).coerceAtMost(queue.size)
            queue.add(insertAt, track)
            c.addMediaItem(insertAt, toMediaItem(track))
            _state.update { it.copy(queue = queue, currentIndex = currentIndex) }
            showToast("已插入下一首")
            persist()
        }
    }

    fun removeFromQueue(ids: List<String>) {
        if (ids.isEmpty()) return
        scope.launch {
            val c = requireController()
            pushRestored(c)
            val removing = ids.toSet()
            val queue = _state.value.queue.toMutableList()
            val currentId = _state.value.currentTrack?.id
            val indices = queue.mapIndexedNotNull { index, track ->
                if (track.id in removing) index else null
            }
            if (indices.isEmpty()) return@launch
            indices.asReversed().forEach { index ->
                queue.removeAt(index)
                c.removeMediaItem(index)
            }
            val removedCurrent = currentId != null && currentId in removing
            when {
                queue.isEmpty() -> {
                    c.clearMediaItems()
                    _state.update {
                        it.copy(
                            queue = emptyList(),
                            currentIndex = -1,
                            currentTrack = null,
                            isPlaying = false,
                            progressMs = 0,
                            durationMs = 0,
                        )
                    }
                }
                removedCurrent -> {
                    val index = _state.value.currentIndex.coerceIn(0, queue.lastIndex)
                    _state.update { it.copy(queue = queue) }
                    c.seekTo(index, 0L)
                    _state.update { it.copy(currentIndex = index, currentTrack = queue[index], error = null) }
                    prepareSelection(c, queue[index])
                }
                else -> {
                    val index = queue.indexOfFirst { it.id == currentId }
                    _state.update { it.copy(queue = queue, currentIndex = index) }
                }
            }
            persist()
        }
    }

    fun moveInQueue(from: Int, to: Int) {
        scope.launch {
            val queue = _state.value.queue.toMutableList()
            if (from !in queue.indices || to !in 0..queue.size) return@launch
            val c = requireController()
            pushRestored(c)
            val currentId = _state.value.currentTrack?.id
            val item = queue.removeAt(from)
            queue.add(if (to > from) to - 1 else to, item)
            c.moveMediaItem(from, to)
            val index = queue.indexOfFirst { it.id == currentId }
            _state.update { it.copy(queue = queue, currentIndex = index) }
            persist()
        }
    }

    fun clearQueue() {
        scope.launch {
            controller?.takeIf { it.isConnected }?.clearMediaItems()
            _state.update {
                it.copy(
                    queue = emptyList(),
                    currentIndex = -1,
                    currentTrack = null,
                    isPlaying = false,
                    progressMs = 0,
                    durationMs = 0,
                )
            }
            persist()
        }
    }

    // MARK: - 传输控制

    fun togglePlay() {
        scope.launch {
            val current = _state.value.currentTrack
            if (current == null) {
                if (_state.value.queue.isNotEmpty()) playFromQueue(0)
                return@launch
            }
            val c = requireController()
            pushRestored(c)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.isPlaying) c.pause() else c.play()
            persist()
        }
    }

    fun next() {
        scope.launch {
            val c = requireController()
            pushRestored(c)
            if (c.hasNextMediaItem()) {
                c.seekToNextMediaItem()
                c.prepare()
                c.play()
            } else {
                // 队列结束且不循环：停在最后一首。
                c.pause()
            }
        }
    }

    /** 播放超过 3 秒时，第一次按上一首回到开头（ExoPlayer 默认行为一致）。 */
    fun previous() {
        scope.launch {
            val c = requireController()
            pushRestored(c)
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.seekToPreviousMediaItem()
            c.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val current = _state.value
        if (current.currentTrack == null) return
        val position = positionMs.coerceIn(0L, current.knownDurationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        controller?.takeIf { it.isConnected }?.seekTo(position)
        _state.update { it.copy(progressMs = position) }
        persist()
    }

    fun setVolume(value: Float) {
        val volume = value.coerceIn(0f, 1f)
        _state.update { it.copy(volume = volume) }
        controller?.takeIf { it.isConnected }?.volume = volume
    }

    fun setRepeatMode(mode: RepeatMode) {
        _state.update { it.copy(repeatMode = mode) }
        controller?.takeIf { it.isConnected }?.repeatMode = mode.toPlayerValue()
        persist()
    }

    fun cycleRepeatMode() {
        setRepeatMode(
            when (_state.value.repeatMode) {
                RepeatMode.NONE -> RepeatMode.ALL
                RepeatMode.ALL -> RepeatMode.ONE
                RepeatMode.ONE -> RepeatMode.NONE
            },
        )
    }

    fun setShuffled(value: Boolean) {
        _state.update { it.copy(isShuffled = value) }
        controller?.takeIf { it.isConnected }?.shuffleModeEnabled = value
        persist()
    }

    fun toggleShuffled() {
        setShuffled(!_state.value.isShuffled)
    }

    // MARK: - 收藏与下载

    fun toggleLike(track: Track) {
        library.toggleFavorite(track)
        showToast(if (library.isFavorite(track.id)) "已加入我喜欢" else "已取消喜欢")
    }

    fun toggleLikeCurrent() {
        _state.value.currentTrack?.let(::toggleLike)
    }

    fun download(track: Track) {
        if (downloads.isDownloaded(track)) {
            showToast("这首歌已在本地下载")
        } else {
            downloads.download(track)
            showToast("已开始下载")
        }
    }

    fun showToast(message: String) {
        _toast.tryEmit(message)
    }

    // MARK: - 连接

    private suspend fun requireController(): MediaController {
        controller?.takeIf { it.isConnected }?.let { return it }
        connecting?.let { return it.await() }

        Log.i(TAG, "requireController: connecting")
        val deferred = scope.async {
            suspendCancellableCoroutine { continuation ->
                val future = MediaController.Builder(
                    context,
                    SessionToken(context, ComponentName(context, PlaybackService::class.java)),
                ).buildAsync()
                Log.i(TAG, "requireController: bind requested")
                future.addListener(
                    {
                        try {
                            continuation.resume(future.get())
                            Log.i(TAG, "requireController: controller connected")
                        } catch (error: Exception) {
                            Log.e(TAG, "requireController: controller failed", error)
                            continuation.resumeWithException(error)
                        }
                    },
                    ContextCompat.getMainExecutor(context),
                )
                continuation.invokeOnCancellation { MediaController.releaseFuture(future) }
            }
        }
        connecting = deferred
        val result = try {
            deferred.await()
        } finally {
            connecting = null
        }
        attach(result)
        return result
    }

    private fun attach(mediaController: MediaController) {
        controller = mediaController
        mediaController.addListener(listener)
        mediaController.volume = _state.value.volume
        _state.update { it.copy(isConnected = true) }
    }

    /** 首次连接时把恢复出来的队列交给播放器。 */
    private fun pushRestored(c: MediaController) {
        if (!needsPush) return
        needsPush = false
        val current = _state.value
        if (current.queue.isEmpty()) return
        val index = current.currentIndex.coerceIn(0, current.queue.lastIndex)
        c.setMediaItems(current.queue.map(::toMediaItem), index, current.progressMs)
        c.repeatMode = current.repeatMode.toPlayerValue()
        c.shuffleModeEnabled = current.isShuffled
    }

    private fun prepareSelection(c: MediaController, track: Track) {
        c.playWhenReady = library.settings().autoPlay
        c.prepare()
        library.addRecentTrack(track)
        persist()
    }

    // MARK: - 音源回写

    private suspend fun observeResolved() {
        resolver.resolved.collect { source ->
            val updated = updateTrack(source.trackId) { old ->
                old.copy(
                    title = source.title.ifEmpty { old.title },
                    artist = source.artist.ifEmpty { old.artist },
                    coverUrl = source.coverUrl.ifEmpty { old.coverUrl },
                    audioMimeType = source.audioMimeType.ifEmpty { old.audioMimeType },
                    duration = if (old.duration == 0.0) source.duration else old.duration,
                    cid = old.cid ?: source.cid.takeIf { it > 0 }?.toString(),
                    aid = old.aid ?: source.aid.takeIf { it > 0 }?.toString(),
                )
            }
            if (updated != null && _state.value.currentTrack?.id == source.trackId) {
                enrich(updated)
            }
        }
    }

    /** 异步补齐音乐元数据（真正的曲名 / 歌手 / 专辑）。 */
    private suspend fun enrich(track: Track) {
        if (!enrichedIds.add(track.id)) return
        val metadata = runCatching { api.metadata(track) }.getOrNull() ?: return
        updateTrack(track.id) { old ->
            old.copy(
                title = metadata.title?.takeIf { it.isNotEmpty() } ?: old.title,
                artist = metadata.artist?.takeIf { it.isNotEmpty() } ?: old.artist,
                albumTitle = metadata.albumTitle?.takeIf { it.isNotEmpty() } ?: old.albumTitle,
                coverUrl = metadata.coverUrl?.takeIf { it.isNotEmpty() } ?: old.coverUrl,
            )
        }
        persist()
    }

    private fun updateTrack(id: String, transform: (Track) -> Track): Track? {
        val queue = _state.value.queue
        val index = queue.indexOfFirst { it.id == id }
        if (index < 0) return null
        val old = queue[index]
        val updated = transform(old)
        if (updated == old) return old
        val list = queue.toMutableList()
        list[index] = updated
        _state.update {
            it.copy(
                queue = list,
                currentTrack = if (it.currentTrack?.id == id) updated else it.currentTrack,
            )
        }
        library.replaceRecentTrack(updated)
        return updated
    }

    // MARK: - 持久化

    private fun restore(): PlayerState {
        if (!stateFile.exists()) return PlayerState()
        val saved = runCatching {
            json.decodeFromString<PersistedPlayerState>(stateFile.readText())
        }.getOrNull() ?: return PlayerState()
        val index = if (saved.currentIndex in saved.queue.indices) saved.currentIndex else -1
        return PlayerState(
            currentTrack = saved.currentTrack ?: saved.queue.getOrNull(index),
            queue = saved.queue,
            currentIndex = index,
            progressMs = (saved.progress * 1000).toLong(),
            durationMs = (saved.duration * 1000).toLong(),
            repeatMode = saved.repeatMode,
            isShuffled = saved.isShuffled,
        )
    }

    private fun persist() {
        val current = _state.value
        val snapshot = PersistedPlayerState(
            currentTrack = current.currentTrack,
            queue = current.queue,
            progress = current.progressMs / 1000.0,
            duration = current.durationMs / 1000.0,
            repeatMode = current.repeatMode,
            isShuffled = current.isShuffled,
            currentIndex = current.currentIndex,
        )
        scope.launch(stateWrites) {
            runCatching {
                val tmp = File(stateFile.parentFile, "${stateFile.name}.tmp")
                tmp.writeText(json.encodeToString(snapshot))
                if (!tmp.renameTo(stateFile)) {
                    stateFile.writeText(tmp.readText())
                    tmp.delete()
                }
            }
        }
    }

    private fun toMediaItem(track: Track): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.albumTitle)
            .setArtworkUri(track.coverUrl.takeIf { it.isNotEmpty() }?.toUri())
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build()
        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(resolver.placeholderUri(track))
            // B 站 DASH 音频以 .m4s 结尾，必须显式声明 MIME，播放器才不会靠扩展名猜类型。
            .setMimeType(
                downloads.offlineMimeType(track)
                    ?: track.audioMimeType?.takeIf { it.isNotEmpty() }
                    ?: MimeTypes.AUDIO_MP4,
            )
            .setMediaMetadata(metadata)
            .build()
    }

    private fun RepeatMode.toPlayerValue(): Int = when (this) {
        RepeatMode.NONE -> Player.REPEAT_MODE_OFF
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }

    private fun Int.toRepeatMode(): RepeatMode = when (this) {
        Player.REPEAT_MODE_ALL -> RepeatMode.ALL
        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
        else -> RepeatMode.NONE
    }

    private companion object {
        const val PROGRESS_INTERVAL = 250L
        const val TAG = "BiliMusic"
    }
}
