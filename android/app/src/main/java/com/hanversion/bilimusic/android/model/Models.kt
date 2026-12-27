package com.hanversion.bilimusic.android.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/**
 * B 站接口里的 id 有时是数字、有时是字符串。
 * 资料库与 WebDAV 同步文件按字符串保存，这里统一兼容两种写法。
 */
object FlexibleStringSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("FlexibleString", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: String) {
        encoder.encodeString(value)
    }

    override fun deserialize(decoder: Decoder): String {
        val input = decoder as? JsonDecoder ?: return decoder.decodeString()
        val primitive = input.decodeJsonElement() as? JsonPrimitive ?: return ""
        return primitive.content
    }
}

private val pageQuery = Regex("[?&]p=(\\d+)(?:[&#]|$)")
private val pageSuffix = Regex("-p(\\d+)$")

/** 字段名与同步文件保持一致，缺省值保证旧同步文件也能解析。 */
@Serializable
data class Track(
    val id: String,
    val title: String = "",
    val artist: String = "",
    val albumTitle: String? = null,
    val coverUrl: String = "",
    val duration: Double = 0.0,
    val videoUrl: String = "",
    val bvid: String = "",
    val audioUrl: String? = null,
    @Serializable(with = FlexibleStringSerializer::class) val aid: String? = null,
    @Serializable(with = FlexibleStringSerializer::class) val cid: String? = null,
    val playCount: Long = 0,
    val isLiked: Boolean = false,
    val likedAt: String? = null,
    /** 仅用于播放与下载过程，不进入资料库或 WebDAV 同步。 */
    val audioMimeType: String? = null,
) {
    val playableBvid: String get() = bvid.ifEmpty { pageSuffix.replace(id, "") }
    val hasVideo: Boolean get() = bvid.isNotBlank() || id.startsWith("BV", ignoreCase = true)
    val pageNumber: Int?
        get() = (pageQuery.find(videoUrl) ?: pageSuffix.find(id))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    val videoPageUrl: String
        get() = "https://www.bilibili.com/video/$playableBvid/" + pageNumber?.let { "?p=$it" }.orEmpty()
    val playbackKey: String get() = "$id:$playableBvid:${cid.orEmpty()}:${pageNumber ?: 0}"
}

@Serializable
data class Playlist(
    val id: String,
    val name: String = "未命名歌单",
    val description: String = "",
    val coverUrl: String = "",
    val tracks: List<Track> = emptyList(),
    val createdAt: String = "",
    val updatedAt: String = "",
)

/** 删除墓碑：双向同步时区分「在此端删除」与「此端从未有过」，避免删除项被对端复活。 */
@Serializable
data class Tombstone(
    val id: String,
    val deletedAt: String,
)

@Serializable
enum class ThemeMode {
    @kotlinx.serialization.SerialName("light") LIGHT,
    @kotlinx.serialization.SerialName("dark") DARK,
    @kotlinx.serialization.SerialName("system") SYSTEM;

    val label: String
        get() = when (this) {
            LIGHT -> "浅色"
            DARK -> "深色"
            SYSTEM -> "跟随系统"
        }
}

@Serializable
enum class RepeatMode {
    @kotlinx.serialization.SerialName("none") NONE,
    @kotlinx.serialization.SerialName("all") ALL,
    @kotlinx.serialization.SerialName("one") ONE,
}

@Serializable
enum class AudioQuality {
    @kotlinx.serialization.SerialName("standard") STANDARD,
    @kotlinx.serialization.SerialName("high") HIGH,
    @kotlinx.serialization.SerialName("lossless") LOSSLESS;

    val label: String
        get() = when (this) {
            STANDARD -> "标准"
            HIGH -> "高品质"
            LOSSLESS -> "无损"
        }
}

@Serializable
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val playQuality: AudioQuality = AudioQuality.HIGH,
    val downloadQuality: AudioQuality = AudioQuality.HIGH,
    val downloadDir: String = "",
    val autoPlay: Boolean = true,
    val showLyrics: Boolean = true,
    val autoSync: Boolean = true,
)

data class UserInfo(
    val isLogin: Boolean = false,
    val mid: Long = 0,
    val uname: String = "",
    val face: String = "",
    val vipType: Int = 0,
    val vipStatus: Int = 0,
)

// ---- 以下为接口层使用的临时模型，不参与持久化 ----

data class SearchItem(
    val bvid: String,
    val aid: Long,
    val title: String,
    val author: String,
    val play: Long,
    val duration: Double,
    val pic: String,
) {
    fun toTrack(): Track = Track(
        id = bvid,
        title = title,
        artist = author,
        coverUrl = pic,
        duration = duration,
        videoUrl = "https://www.bilibili.com/video/$bvid",
        bvid = bvid,
        aid = aid.toString(),
        playCount = play,
    )
}

data class UpUser(
    val mid: Long,
    val name: String,
    val sign: String,
    val fans: Long,
    val videos: Long,
    val avatar: String,
)

data class VideoPage(
    val cid: Long,
    val page: Int,
    val part: String,
    val duration: Double,
)

data class VideoDetail(
    val bvid: String,
    val aid: Long,
    val title: String,
    val desc: String,
    val pic: String,
    val ownerName: String,
    val ownerMid: Long,
    val duration: Double,
    val cid: Long,
    val videos: Int,
    val pages: List<VideoPage>,
    val view: Long,
) {
    fun cidForPage(page: Int?): Long? {
        if (page != null) {
            pages.firstOrNull { it.page == page }?.let { return it.cid.takeIf { id -> id > 0 } }
            if (page != 1) return null
        }
        return cid.takeIf { it > 0 } ?: pages.firstOrNull()?.cid?.takeIf { it > 0 }
    }
}

data class AudioStream(
    val id: Int,
    val bandwidth: Long,
    val mimeType: String,
    val baseUrl: String,
)

data class TrackSource(
    val trackId: String,
    val bvid: String,
    val aid: Long,
    val cid: Long,
    val title: String,
    val artist: String,
    val coverUrl: String,
    val duration: Double,
    val audioUrl: String,
    val audioQuality: Int,
    val audioMimeType: String,
)

data class VideoInfo(
    val bvid: String,
    val aid: Long,
    val cid: Long,
    val title: String,
    val desc: String,
    val pic: String,
    val ownerName: String,
    val ownerMid: Long,
    val duration: Double,
    val view: Long,
    val like: Long,
    val favorite: Long,
    val audioUrl: String? = null,
) {
    fun toTrack(): Track = Track(
        id = bvid,
        title = title,
        artist = ownerName,
        coverUrl = pic,
        duration = duration,
        videoUrl = "https://www.bilibili.com/video/$bvid",
        bvid = bvid,
        audioUrl = audioUrl,
        aid = aid.toString(),
        cid = if (cid > 0) cid.toString() else null,
        playCount = view,
    )
}

data class MusicSong(
    val bvid: String,
    val aid: String,
    val cid: String,
    val title: String,
    val artist: String,
    val coverUrl: String,
    val album: String,
    val publishTime: String? = null,
) {
    fun toTrack(): Track = Track(
        id = bvid,
        title = title,
        artist = artist,
        albumTitle = album.ifEmpty { null },
        coverUrl = coverUrl,
        videoUrl = "https://www.bilibili.com/video/$bvid",
        bvid = bvid,
        aid = aid.ifEmpty { null },
        cid = cid.ifEmpty { null },
    )
}

data class FavoriteFolder(
    val id: Long,
    val title: String,
    val mediaCount: Int,
    val coverUrl: String,
    val description: String,
    val updatedAt: Long,
)

data class HistoryCursor(
    val max: Long = 0,
    val viewAt: Long = 0,
    val business: String = "",
)

data class DynamicVideo(
    val id: String,
    val bvid: String,
    val aid: String,
    val cid: String,
    val title: String,
    val coverUrl: String,
    val duration: Double,
    val playCount: Long,
    val author: String,
    val authorMid: Long,
    val publishedAt: Long,
    val audioUrl: String? = null,
) {
    fun toTrack(): Track = Track(
        id = "dynamic-$bvid",
        title = title,
        artist = author,
        coverUrl = coverUrl,
        duration = duration,
        videoUrl = "https://www.bilibili.com/video/$bvid",
        bvid = bvid,
        audioUrl = audioUrl,
        aid = aid.ifEmpty { null },
        cid = cid.ifEmpty { null },
        playCount = playCount,
    )
}

data class VideoComment(
    val id: Long,
    val author: String,
    val avatar: String,
    val message: String,
    val like: Long,
    val createdAt: Long,
)

/** 视频页里的音乐元数据（真正的曲名 / 歌手 / 专辑）。 */
data class MusicMetadata(
    val title: String? = null,
    val artist: String? = null,
    val albumTitle: String? = null,
    val coverUrl: String? = null,
)

/** 播放队列与播放状态的持久化快照。 */
@Serializable
data class PersistedPlayerState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val progress: Double = 0.0,
    val duration: Double = 0.0,
    val repeatMode: RepeatMode = RepeatMode.NONE,
    val isShuffled: Boolean = false,
    val currentIndex: Int = -1,
)
