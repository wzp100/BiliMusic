package com.hanversion.bilimusic.android.player

import android.net.Uri
import androidx.core.net.toUri
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.DownloadManager
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.model.TrackSource
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 播放音源解析。
 *
 * 播放地址在真正起播时才解析：队列里的曲目只带 `bilimusic://track?...` 占位地址，
 * ExoPlayer 打开数据源时由 [BiliResolvingDataSource] 调到这里。
 * 顺序与 Apple 端 `PlayerController.start` 一致：本地下载 > 曲目自带地址 > 接口解析。
 */
@Singleton
class TrackResolver @Inject constructor(
    private val api: BiliApi,
    private val library: LibraryStore,
    private val downloads: DownloadManager,
) {
    private data class CacheEntry(val source: TrackSource, val savedAt: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    private val _resolved = MutableSharedFlow<TrackSource>(extraBufferCapacity = 16)
    val resolved: SharedFlow<TrackSource> = _resolved.asSharedFlow()

    /** 在 ExoPlayer 的加载线程上同步调用。 */
    fun resolveBlocking(uri: Uri): Uri = runBlocking { resolve(uri) }

    suspend fun resolve(uri: Uri): Uri {
        val track = trackFrom(uri)
        downloads.localFile(track)?.let { return Uri.fromFile(it) }

        val direct = track.audioUrl
        if (!direct.isNullOrEmpty() && !direct.startsWith(SCHEME)) return direct.toUri()

        val quality = library.settings().playQuality
        val key = "${track.id}|${quality.name}"
        cache[key]?.let { entry ->
            if (System.currentTimeMillis() - entry.savedAt < TTL) return entry.source.audioUrl.toUri()
            cache.remove(key)
        }

        val source = api.extractAudio(
            trackId = track.id,
            bvid = track.playableBvid,
            aid = track.aid,
            cid = track.cid,
            quality = quality,
        )
        cache[key] = CacheEntry(source, System.currentTimeMillis())
        _resolved.tryEmit(source)
        return source.audioUrl.toUri()
    }

    fun peekCached(trackId: String): TrackSource? {
        val quality = library.settings().playQuality
        val entry = cache["$trackId|${quality.name}"] ?: return null
        return entry.source.takeIf { System.currentTimeMillis() - entry.savedAt < TTL }
    }

    /** 把曲目编码成占位地址，解析所需的字段都在 query 里。 */
    fun placeholderUri(track: Track): Uri = Uri.Builder()
        .scheme(SCHEME)
        .authority(AUTHORITY)
        .appendQueryParameter("id", track.id)
        .appendQueryParameter("bvid", track.bvid)
        .appendQueryParameter("aid", track.aid.orEmpty())
        .appendQueryParameter("cid", track.cid.orEmpty())
        .appendQueryParameter("url", track.audioUrl.orEmpty())
        .build()

    private fun trackFrom(uri: Uri): Track = Track(
        id = uri.getQueryParameter("id").orEmpty(),
        bvid = uri.getQueryParameter("bvid").orEmpty(),
        aid = uri.getQueryParameter("aid")?.takeIf { it.isNotEmpty() },
        cid = uri.getQueryParameter("cid")?.takeIf { it.isNotEmpty() },
        audioUrl = uri.getQueryParameter("url")?.takeIf { it.isNotEmpty() },
    )

    companion object {
        const val SCHEME = "bilimusic"
        const val AUTHORITY = "track"

        /** 播放 URL 会过期，因此只保留 45 分钟。 */
        private const val TTL = 45 * 60 * 1000L
    }
}
