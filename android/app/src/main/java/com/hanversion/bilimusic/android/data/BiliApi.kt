package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.core.BiliSession
import com.hanversion.bilimusic.android.core.PersistentCookieJar
import com.hanversion.bilimusic.android.core.RsaEncrypt
import com.hanversion.bilimusic.android.core.asArray
import com.hanversion.bilimusic.android.core.asObject
import com.hanversion.bilimusic.android.core.bool
import com.hanversion.bilimusic.android.core.double
import com.hanversion.bilimusic.android.core.int
import com.hanversion.bilimusic.android.core.long
import com.hanversion.bilimusic.android.core.normalizeBiliImageUrl
import com.hanversion.bilimusic.android.core.parseCountText
import com.hanversion.bilimusic.android.core.parseDuration
import com.hanversion.bilimusic.android.core.string
import com.hanversion.bilimusic.android.core.stringOrNull
import com.hanversion.bilimusic.android.core.stripHtml
import com.hanversion.bilimusic.android.model.AudioQuality
import com.hanversion.bilimusic.android.model.AudioStream
import com.hanversion.bilimusic.android.model.DynamicVideo
import com.hanversion.bilimusic.android.model.FavoriteFolder
import com.hanversion.bilimusic.android.model.HistoryCursor
import com.hanversion.bilimusic.android.model.MusicMetadata
import com.hanversion.bilimusic.android.model.MusicSong
import com.hanversion.bilimusic.android.model.SearchItem
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.model.TrackSource
import com.hanversion.bilimusic.android.model.UpUser
import com.hanversion.bilimusic.android.model.UserInfo
import com.hanversion.bilimusic.android.model.VideoComment
import com.hanversion.bilimusic.android.model.VideoDetail
import com.hanversion.bilimusic.android.model.VideoInfo
import com.hanversion.bilimusic.android.model.VideoPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

data class SearchPage(val items: List<SearchItem>, val totalPages: Int, val totalResults: Long)

data class UserSearchPage(val items: List<UpUserItem>, val totalPages: Int, val totalResults: Long)

data class UserVideosPage(val items: List<SearchItem>, val total: Long)

data class FavoriteFolderPage(val info: FavoriteFolder?, val tracks: List<Track>, val hasMore: Boolean)

data class HistoryPage(val tracks: List<Track>, val cursor: HistoryCursor, val hasMore: Boolean)

data class DynamicPage(val videos: List<DynamicVideo>, val hasMore: Boolean, val offset: String)

data class CommentsPage(val items: List<VideoComment>, val total: Long)

data class QrCode(val url: String, val key: String)

sealed class QrPollStatus {
    data object Pending : QrPollStatus()
    data object Scanned : QrPollStatus()
    data object Confirmed : QrPollStatus()
    data object Expired : QrPollStatus()
    data class Failed(val message: String) : QrPollStatus()
}

/** 人机验证参数：登录密钥 token 与极验 gt / challenge。 */
data class CaptchaChallenge(
    val token: String,
    val type: String,
    val gt: String,
    val challenge: String,
)

/** 登录公钥与盐值；盐值有效期只有 20 秒。 */
data class LoginKey(val salt: String, val publicKey: String)

data class Country(val id: Int, val name: String, val code: String)

/**
 * Bilibili 接口封装。
 *
 * 端点、参数与回退策略与 Apple 端 `Core/BiliAPI.swift` 一一对应，
 * 便于三端（Electron / Apple / Android）共用同一份接口约定。
 */
@Singleton
class BiliApi @Inject constructor(
    internal val session: BiliSession,
) {

    // MARK: - 用户

    suspend fun nav(): UserInfo {
        val data = session.send("/x/web-interface/nav").asObject()
        if (data["isLogin"].string().isBlank()) throw BiliError.Decode("无法确认账号状态")
        return UserInfo(
            isLogin = data["isLogin"].bool(),
            mid = data["mid"].long(),
            uname = data["uname"].string(),
            face = normalizeBiliImageUrl(data["face"].string()),
            vipType = data["vipType"].int(),
            vipStatus = data["vipStatus"].int(),
        )
    }

    internal suspend fun verifiedUser(): UserInfo {
        if (!session.cookieJar.hasSession()) throw BiliError.Unsupported("未收到登录凭据，请继续验证或使用网页登录")
        val user = try {
            nav()
        } catch (error: BiliError.Api) {
            if (error.code != -101) throw error
            throw BiliError.Unsupported("B 站尚未确认登录，请重新检查或继续验证")
        }
        val cookieMid = session.cookieJar.loadForRequest(PersistentCookieJar.NAV)
            .firstOrNull { it.name == "DedeUserID" }?.value?.toLongOrNull()
        if (!user.isLogin || user.mid <= 0 || (cookieMid != null && cookieMid != user.mid)) {
            throw BiliError.Unsupported("未能确认登录账号，请重试")
        }
        return user
    }

    // MARK: - 搜索

    suspend fun searchVideo(keyword: String, page: Int = 1, pageSize: Int = 20): SearchPage {
        val data = session.sendSigned(
            "/x/web-interface/wbi/search/type",
            params = mapOf(
                "search_type" to "video",
                "keyword" to keyword,
                "page" to page.toString(),
                "page_size" to pageSize.toString(),
            ),
        ).asObject()

        val items = data["result"].asArray().mapNotNull { row ->
            val bvid = row["bvid"].string()
            if (bvid.isEmpty()) return@mapNotNull null
            SearchItem(
                bvid = bvid,
                aid = row["aid"].long(),
                title = stripHtml(row["title"].string()),
                author = row["author"].string(),
                play = row["play"].long(),
                duration = parseDuration(row["duration"]),
                pic = normalizeBiliImageUrl(row["pic"].string()),
            )
        }
        val totalResults = data["numResults"].long()
        val totalPages = data["numPages"].int().takeIf { it != 0 }
            ?: max(1, ceil(totalResults / pageSize.toDouble()).toInt())
        return SearchPage(items, totalPages, totalResults)
    }

    suspend fun searchUser(keyword: String, page: Int = 1, pageSize: Int = 20): UserSearchPage {
        val data = session.sendSigned(
            "/x/web-interface/wbi/search/type",
            params = mapOf(
                "search_type" to "bili_user",
                "keyword" to keyword,
                "page" to page.toString(),
                "page_size" to pageSize.toString(),
            ),
        ).asObject()
        val items = data["result"].asArray().mapNotNull { row ->
            val mid = row["mid"].long()
            if (mid <= 0) return@mapNotNull null
            UpUserItem(
                mid = mid,
                name = row["uname"].string(),
                sign = row["usign"].string(),
                fans = row["fans"].long(),
                videos = row["videos"].long(),
                avatar = normalizeBiliImageUrl(row["upic"].string()),
            )
        }
        val totalResults = data["numResults"].long()
        return UserSearchPage(items, data["numPages"].int().takeIf { it != 0 } ?: 1, totalResults)
    }

    /** UP 主投稿列表。该接口有 -352 风控，需要完整浏览器指纹与 Cookie。 */
    suspend fun userVideos(
        mid: Long,
        page: Int = 1,
        pageSize: Int = 30,
        order: String = "pubdate",
    ): UserVideosPage {
        val data = session.sendSigned(
            "/x/space/wbi/arc/search",
            params = mapOf(
                "mid" to mid.toString(),
                "pn" to page.toString(),
                "ps" to pageSize.toString(),
                "order" to order,
                "platform" to "web",
            ),
            referer = "https://space.bilibili.com/$mid/video",
        ).asObject()
        val list = data["list"].asObject()
        val items = list["vlist"].asArray().mapNotNull { row ->
            val bvid = row["bvid"].string()
            if (bvid.isEmpty()) return@mapNotNull null
            SearchItem(
                bvid = bvid,
                aid = row["aid"].long(),
                title = stripHtml(row["title"].string()),
                author = row["author"].string(),
                play = row["play"].long(),
                duration = parseDuration(row["length"]),
                pic = normalizeBiliImageUrl(row["pic"].string()),
            )
        }
        return UserVideosPage(items, data["page"].asObject()["count"].long())
    }

    // MARK: - 视频

    suspend fun detail(bvid: String): VideoDetail {
        val data = session.send("/x/web-interface/view", params = mapOf("bvid" to bvid)).asObject()
        val owner = data["owner"].asObject()
        val stat = data["stat"].asObject()
        return VideoDetail(
            bvid = data["bvid"].string(),
            aid = data["aid"].long(),
            title = data["title"].string(),
            desc = data["desc"].string(),
            pic = normalizeBiliImageUrl(data["pic"].string()),
            ownerName = owner["name"].string(),
            ownerMid = owner["mid"].long(),
            duration = parseDuration(data["duration"]),
            cid = data["cid"].long(),
            videos = data["videos"].int(),
            pages = data["pages"].asArray().mapIndexed { index, row ->
                VideoPage(
                    cid = row["cid"].long(),
                    page = row["page"].int().takeIf { it != 0 } ?: (index + 1),
                    part = row["part"].string(),
                    duration = parseDuration(row["duration"]),
                )
            },
            view = stat["view"].long(),
        )
    }

    // MARK: - 音频流

    /** `fnval=16` 请求 DASH 格式以拿到独立音频流。 */
    suspend fun playUrl(bvid: String?, aid: Long?, cid: Long): List<AudioStream> {
        val params = mutableMapOf(
            "cid" to cid.toString(),
            "qn" to "0",
            "fnver" to "0",
            "fnval" to "16",
            "fourk" to "1",
        )
        if (!bvid.isNullOrEmpty()) {
            params["bvid"] = bvid
        } else if (aid != null && aid > 0) {
            params["avid"] = aid.toString()
        }
        val data = session.send("/x/player/playurl", params = params).asObject()
        val dash = data["dash"].asObject()
        return dash["audio"].asArray().map { row ->
            AudioStream(
                id = row["id"].int(),
                bandwidth = row["bandwidth"].long(),
                mimeType = row["mimeType"].string(),
                baseUrl = row["baseUrl"].string().ifEmpty { row["base_url"].string() },
            )
        }
    }

    /** 按设置选择音质。DASH 流缺失时会退回当前最高可用档位。 */
    fun bestAudio(streams: List<AudioStream>, quality: AudioQuality): AudioStream? {
        val target: Long? = when (quality) {
            AudioQuality.STANDARD -> 64_000
            AudioQuality.HIGH -> 192_000
            AudioQuality.LOSSLESS -> null
        }
        if (target != null) {
            val match = streams.minByOrNull { abs(it.bandwidth - target) }
            if (match != null) return match
        }
        return streams.maxByOrNull { it.bandwidth }
    }

    private data class PlayableIdentity(val bvid: String, val aid: Long, val cid: Long)

    /**
     * 一键从 BV 号解析可播放音源。
     *
     * fallback 用于音乐中心曲目：部分曲目的 bvid 稿件已不存在
     * （`/x/web-interface/view` 返回 -404），但其音乐原生流可经 avid+cid 直取。
     */
    suspend fun extractAudio(
        trackId: String,
        bvid: String,
        aid: String?,
        cid: String?,
        quality: AudioQuality,
    ): TrackSource {
        try {
            val identity = playableIdentity(bvid, aid, cid)
            var source = source(trackId, identity, quality)
            val detail = runCatching { detail(identity.bvid) }.getOrNull()
            if (detail != null) {
                source = source.copy(
                    title = detail.title,
                    artist = detail.ownerName,
                    coverUrl = detail.pic,
                    duration = if (source.duration == 0.0) detail.duration else source.duration,
                )
            }
            return source
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val aidValue = aid?.toLongOrNull()?.takeIf { it != 0L }
            val cidValue = cid?.toLongOrNull()?.takeIf { it != 0L }
            if (aidValue == null || cidValue == null) throw error
            return extractAudioByAvidCid(trackId, aidValue, cidValue, bvid, quality)
        }
    }

    private suspend fun playableIdentity(bvid: String, aid: String?, cid: String?): PlayableIdentity {
        val aidValue = aid?.toLongOrNull()?.takeIf { it != 0L }
        val cidValue = cid?.toLongOrNull()?.takeIf { it != 0L }
        if (aidValue != null && cidValue != null) return PlayableIdentity(bvid, aidValue, cidValue)
        val detail = detail(bvid)
        return PlayableIdentity(detail.bvid, detail.aid, detail.cid)
    }

    private suspend fun source(trackId: String, identity: PlayableIdentity, quality: AudioQuality): TrackSource {
        val streams = try {
            playUrl(identity.bvid, null, identity.cid)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            // 多 P 或音乐中心曲目：退回 avid 直取。
            playUrl(null, identity.aid, identity.cid)
        }
        val best = bestAudio(streams, quality) ?: throw BiliError.Unsupported("没有可用的音频流")
        return TrackSource(
            trackId = trackId,
            bvid = identity.bvid,
            aid = identity.aid,
            cid = identity.cid,
            title = "",
            artist = "",
            coverUrl = "",
            duration = 0.0,
            audioUrl = best.baseUrl,
            audioQuality = best.id,
            audioMimeType = best.mimeType,
        )
    }

    /** 不经 view 接口直取音频流；封面与标题由调用方保留。 */
    suspend fun extractAudioByAvidCid(
        trackId: String,
        aid: Long,
        cid: Long,
        bvid: String = "",
        quality: AudioQuality,
    ): TrackSource {
        val streams = playUrl(null, aid, cid)
        val best = bestAudio(streams, quality) ?: throw BiliError.Unsupported("没有可用的音频流")
        return TrackSource(
            trackId = trackId,
            bvid = bvid,
            aid = aid,
            cid = cid,
            title = "",
            artist = "",
            coverUrl = "",
            duration = 0.0,
            audioUrl = best.baseUrl,
            audioQuality = best.id,
            audioMimeType = best.mimeType,
        )
    }

    /** 多 P 视频展开为专辑队列：单集标题优先，视频总标题作为专辑名。 */
    suspend fun pageTracks(track: Track): List<Track> {
        val bvid = track.bvid.ifEmpty { track.id }
        if (bvid.isEmpty()) return listOf(track)
        val detail = detail(bvid)
        if (detail.pages.size <= 1) return listOf(track)

        return detail.pages.map { page ->
            track.copy(
                id = "$bvid-p${page.page}",
                title = page.part.ifEmpty { detail.title },
                albumTitle = detail.title,
                artist = detail.ownerName,
                coverUrl = detail.pic,
                duration = page.duration,
                videoUrl = "https://www.bilibili.com/video/$bvid?p=${page.page}",
                bvid = bvid,
                aid = detail.aid.toString(),
                cid = page.cid.toString(),
                audioUrl = null,
            )
        }
    }

    // MARK: - 发现 / 排行

    private fun parseVideoInfo(row: JsonObject): VideoInfo {
        val stat = row["stat"].asObject()
        val owner = row["owner"].asObject()
        val description = row["description"].string()
        val pic = row["pic"].string()
        val cover = row["cover"].string()
        val author = row["author"].string()
        val play = row["play"].long()
        val favorites = row["favorites"].long()
        return VideoInfo(
            bvid = row["bvid"].string(),
            aid = row["aid"].long(),
            cid = row["cid"].long(),
            title = row["title"].string(),
            desc = description.ifEmpty { row["desc"].string() },
            pic = normalizeBiliImageUrl(pic.ifEmpty { cover }),
            ownerName = author.ifEmpty { owner["name"].string() },
            ownerMid = row["mid"].long().takeIf { it != 0L } ?: owner["mid"].long(),
            duration = parseDuration(row["duration"]),
            view = play.takeIf { it != 0L } ?: stat["view"].long(),
            like = stat["like"].long(),
            favorite = favorites.takeIf { it != 0L } ?: stat["favorite"].long(),
        )
    }

    /** 音乐区排行榜。该页面由 `/x/web-interface/ranking/v2?rid=1003` 注水。 */
    suspend fun musicRanking(): List<VideoInfo> {
        val data = session.send(
            "/x/web-interface/ranking/v2",
            params = mapOf(
                "rid" to "1003",
                "type" to "all",
                "web_location" to "333.934",
                "_" to System.currentTimeMillis().toString(),
            ),
            referer = BiliSession.MUSIC_RANK_PAGE,
        ).asObject()
        return data["list"].asArray().map { parseVideoInfo(it) }
    }

    /** 音乐频道推荐。动态分区接口已下线，失败时退回个性化推荐。 */
    suspend fun musicChannel(page: Int = 1, pageSize: Int = 20): List<VideoInfo> {
        try {
            val data = session.send(
                "/x/web-interface/dynamic/region",
                params = mapOf("rid" to "3", "pn" to page.toString(), "ps" to pageSize.toString()),
            ).asObject()
            val list = data["archives"].asArray()
            if (list.isNotEmpty()) return list.map { parseVideoInfo(it) }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            // 落回通用推荐。
        }
        val fallback = session.send(
            "/x/web-interface/wbi/index/top/feed/rcmd",
            params = mapOf(
                "ps" to pageSize.toString(),
                "fresh_idx" to page.toString(),
                "fresh_idx_1h" to page.toString(),
                "feed_version" to "V8",
            ),
        ).asObject()
        return fallback["item"].asArray()
            .map { parseVideoInfo(it) }
            .filter { it.bvid.isNotEmpty() }
    }

    suspend fun popular(pageSize: Int = 10, page: Int = 1): List<VideoInfo> {
        val data = session.send(
            "/x/web-interface/popular",
            params = mapOf("ps" to pageSize.toString(), "pn" to page.toString()),
        ).asObject()
        return data["list"].asArray().map { parseVideoInfo(it) }
    }

    // MARK: - 音乐中心

    private fun mapMusicSong(row: JsonObject, allowPseudoBvid: Boolean): MusicSong? {
        val related = row["related_archive"].asObject()
        val playable = related["bvid"].string()
        val topBvid = row["bvid"].string()
        val bvid = playable.ifEmpty { topBvid }
        if (bvid.isEmpty()) return null
        if (!allowPseudoBvid && playable.isEmpty()) return null

        return MusicSong(
            bvid = bvid,
            aid = row["aid"].string(),
            cid = row["cid"].string(),
            title = row["music_title"].string(),
            artist = row["author"].string(),
            coverUrl = normalizeBiliImageUrl(row["cover"].string()),
            album = row["album"].string(),
            publishTime = row["publish_time"].stringOrNull(),
        )
    }

    /** 综合热歌榜（无需 WBI / csrf）。 */
    suspend fun comprehensiveRank(pageSize: Int = 30): List<MusicSong> {
        val data = session.send(
            "/x/centralization/interface/music/comprehensive/web/rank",
            params = mapOf("pn" to "1", "ps" to pageSize.toString()),
        ).asObject()
        return data["list"].asArray().mapNotNull { mapMusicSong(it, allowPseudoBvid = false) }
    }

    suspend fun newSongs(): List<MusicSong> {
        val data = session.send("/x/centralization/interface/new/music").asObject()
        return data["list"].asArray().mapNotNull { mapMusicSong(it, allowPseudoBvid = true) }
    }

    // MARK: 视频页音乐元数据
    //
    // 视频页会用「发现《曲名》」标注 BGM，并带 music_id。抓取该页与
    // bgm/detail 后可把视频标题替换为真正的曲名/歌手/专辑。

    @Volatile
    private var metadataCache: Pair<Long, List<MusicSong>>? = null
    private val pageCache = ConcurrentHashMap<String, Pair<Long, MusicMetadata?>>()

    suspend fun metadata(track: Track): MusicMetadata? {
        pageMetadata(track)?.let { return it }
        val matched = matchMusic(cachedMusicMetadata(), track) ?: return null
        return MusicMetadata(
            title = matched.title,
            artist = matched.artist,
            albumTitle = matched.album.ifEmpty { null },
            coverUrl = matched.coverUrl,
        )
    }

    private suspend fun cachedMusicMetadata(): List<MusicSong> {
        val cached = metadataCache
        if (cached != null && System.currentTimeMillis() - cached.first < METADATA_CACHE_TTL) {
            return cached.second
        }
        val items = coroutineScope {
            val rank = async { runCatching { comprehensiveRank(pageSize = 60) }.getOrDefault(emptyList()) }
            val fresh = async { runCatching { newSongs() }.getOrDefault(emptyList()) }
            rank.await() + fresh.await()
        }
        val seen = HashSet<String>()
        val unique = items.filter { seen.add("${it.bvid}:${it.aid}:${it.cid}") }
        metadataCache = System.currentTimeMillis() to unique
        return unique
    }

    private fun matchMusic(items: List<MusicSong>, track: Track): MusicSong? {
        val cid = track.cid
        if (!cid.isNullOrEmpty()) return items.firstOrNull { it.cid == cid }
        if (track.bvid.isNotEmpty()) {
            val matches = items.filter { it.bvid == track.bvid }
            if (matches.size == 1) return matches.first()
        }
        val aid = track.aid
        if (!aid.isNullOrEmpty()) {
            val matches = items.filter { it.aid == aid }
            if (matches.size == 1) return matches.first()
        }
        return null
    }

    private suspend fun pageMetadata(track: Track): MusicMetadata? {
        if (track.bvid.isEmpty()) return null
        val pageUrl = videoPageUrl(track)

        pageCache[pageUrl]?.let { (at, value) ->
            if (System.currentTimeMillis() - at < PAGE_CACHE_TTL) return value
        }

        val metadata = try {
            val html = session.sendText(pageUrl, referer = "https://www.bilibili.com")
            var result = parsePageMetadata(html)
            val musicId = musicIdFrom(html)
            if (!musicId.isNullOrEmpty()) {
                runCatching { bgmDetail(musicId) }.getOrNull()?.let { result = mergeMetadata(result, it) }
            }
            result
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }
        pageCache[pageUrl] = System.currentTimeMillis() to metadata
        return metadata
    }

    private fun videoPageUrl(track: Track): String {
        val p = track.videoUrl.substringAfter("?p=", "").substringBefore("&").toIntOrNull()
        return if (p != null && p > 0) {
            "https://www.bilibili.com/video/${track.bvid}/?p=$p"
        } else {
            "https://www.bilibili.com/video/${track.bvid}/"
        }
    }

    private fun parsePageMetadata(html: String): MusicMetadata? {
        val title = DISCOVER_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
        return title?.takeIf { it.isNotEmpty() }?.let { MusicMetadata(title = it) }
    }

    private fun musicIdFrom(html: String): String? = MUSIC_ID_REGEX.find(html)?.groupValues?.getOrNull(1)

    private suspend fun bgmDetail(musicId: String): MusicMetadata {
        val data = session.send(
            "/x/copyright-music-publicity/bgm/detail",
            params = mapOf("music_id" to musicId, "relation_from" to "bgm_page"),
        ).asObject()
        val artists = data["artists_list"].asArray()
            .map { it["name"].string() }
            .filter { it.isNotEmpty() }
        val artist = if (artists.isEmpty()) {
            data["origin_artist_list"].stringOrNull() ?: data["origin_artist"].string()
        } else {
            artists.joinToString("、")
        }
        return MusicMetadata(
            title = data["music_title"].stringOrNull(),
            artist = artist.ifEmpty { null },
            albumTitle = data["album"].stringOrNull(),
            coverUrl = normalizeBiliImageUrl(data["mv_cover"].string()).ifEmpty { null },
        )
    }

    private fun mergeMetadata(base: MusicMetadata?, detail: MusicMetadata?): MusicMetadata? {
        if (base == null && detail == null) return null
        return MusicMetadata(
            title = detail?.title ?: base?.title,
            artist = detail?.artist ?: base?.artist,
            albumTitle = detail?.albumTitle ?: base?.albumTitle,
            coverUrl = detail?.coverUrl ?: base?.coverUrl,
        )
    }

    // MARK: - 收藏夹

    suspend fun folders(mid: Long): List<FavoriteFolder> {
        val data = session.send(
            "/x/v3/fav/folder/created/list-all",
            params = mapOf("up_mid" to mid.toString()),
        ).asObject()
        return data["list"].asArray().map { row ->
            FavoriteFolder(
                id = row["id"].long(),
                title = row["title"].stringOrNull() ?: "未命名收藏夹",
                mediaCount = row["media_count"].int(),
                coverUrl = normalizeBiliImageUrl(row["cover"].string()),
                description = row["intro"].string(),
                updatedAt = row["mtime"].long(),
            )
        }
    }

    suspend fun folderTracks(mediaId: Long, page: Int = 1, pageSize: Int = 40): FavoriteFolderPage {
        val data = session.send(
            "/x/v3/fav/resource/list",
            params = mapOf(
                "media_id" to mediaId.toString(),
                "pn" to page.toString(),
                "ps" to pageSize.toString(),
                "keyword" to "",
                "order" to "mtime",
                "type" to "0",
                "tid" to "0",
                "platform" to "web",
            ),
        ).asObject()
        val tracks = data["medias"].asArray().mapNotNull { row ->
            val bvid = row["bvid"].stringOrNull() ?: row["bv_id"].string()
            if (bvid.isEmpty()) return@mapNotNull null
            val upper = row["upper"].asObject()
            Track(
                id = "bili-fav-$mediaId-$bvid",
                title = row["title"].stringOrNull() ?: "未命名视频",
                artist = upper["name"].stringOrNull() ?: "Bilibili 用户",
                coverUrl = normalizeBiliImageUrl(row["cover"].string()),
                duration = parseDuration(row["duration"]),
                videoUrl = "https://www.bilibili.com/video/$bvid",
                bvid = bvid,
                aid = row["id"].long().toString(),
                playCount = row["cnt_info"].asObject()["play"].long(),
            )
        }

        val rawInfo = data["info"].asObject()
        val info = if (rawInfo.isEmpty()) {
            null
        } else {
            FavoriteFolder(
                id = rawInfo["id"].long(),
                title = rawInfo["title"].stringOrNull() ?: "未命名收藏夹",
                mediaCount = rawInfo["media_count"].int().takeIf { it != 0 } ?: tracks.size,
                coverUrl = normalizeBiliImageUrl(rawInfo["cover"].string()).ifEmpty {
                    tracks.firstOrNull { it.coverUrl.isNotEmpty() }?.coverUrl ?: ""
                },
                description = rawInfo["intro"].string(),
                updatedAt = rawInfo["mtime"].long(),
            )
        }
        return FavoriteFolderPage(info, tracks, data["has_more"].bool())
    }

    /** 写入官方收藏夹。需要登录且携带 CSRF token。 */
    suspend fun addToFolder(aid: Long, mediaId: Long) {
        val csrf = session.csrfToken() ?: throw BiliError.NotLoggedIn
        session.send(
            "/x/v3/fav/resource/deal",
            method = "POST",
            form = mapOf(
                "rid" to aid.toString(),
                "type" to "2",
                "add_media_ids" to mediaId.toString(),
                "del_media_ids" to "",
                "csrf" to csrf,
            ),
        )
    }

    // MARK: - 官方历史记录

    suspend fun history(cursor: HistoryCursor, pageSize: Int = 30): HistoryPage {
        val data = session.send(
            "/x/web-interface/history/cursor",
            params = mapOf(
                "max" to cursor.max.toString(),
                "view_at" to cursor.viewAt.toString(),
                "business" to cursor.business,
                "ps" to pageSize.toString(),
            ),
        ).asObject()

        val tracks = data["list"].asArray().mapNotNull { row ->
            val history = row["history"].asObject()
            val business = history["business"].string()
            if (business.isNotEmpty() && business != "archive") return@mapNotNull null
            val bvid = history["bvid"].string()
            if (bvid.isEmpty()) return@mapNotNull null
            Track(
                id = "bili-history-$bvid",
                title = row["title"].stringOrNull() ?: "未命名视频",
                artist = row["author_name"].stringOrNull() ?: "Bilibili 用户",
                coverUrl = normalizeBiliImageUrl(row["cover"].string()),
                duration = parseDuration(row["duration"]),
                videoUrl = "https://www.bilibili.com/video/$bvid",
                bvid = bvid,
                aid = history["oid"].long().toString(),
                cid = history["cid"].long().toString(),
            )
        }

        val raw = data["cursor"].asObject()
        val next = HistoryCursor(
            max = raw["max"].long(),
            viewAt = raw["view_at"].long(),
            business = raw["business"].string(),
        )
        val hasMore = tracks.isNotEmpty() && (next.max != 0L || next.viewAt != 0L)
        return HistoryPage(tracks, next, hasMore)
    }

    // MARK: - 关注动态（播客）

    suspend fun followingVideos(pageSize: Int = 20, offset: String = ""): DynamicPage {
        val data = session.send(
            "/x/polymer/web-dynamic/v1/feed/all",
            params = mapOf(
                "type" to "video",
                "timezone_offset" to "-480",
                "features" to "itemOpusStyle,listOnlyfans,opusBigCover,onlyfansVote,decorationCard",
                "offset" to offset,
            ),
        ).asObject()
        val user = session.currentUser
        val videos = data["items"].asArray().mapNotNull { row ->
            val modules = row["modules"].asObject()
            val major = modules["module_dynamic"].asObject()["major"].asObject()
            val archive = major["archive"].asObject()
            val author = modules["module_author"].asObject()
            val bvid = archive["bvid"].string()
            if (bvid.isEmpty()) return@mapNotNull null
            DynamicVideo(
                id = row["id_str"].stringOrNull() ?: bvid,
                bvid = bvid,
                aid = archive["aid"].string(),
                cid = archive["cid"].string(),
                title = archive["title"].stringOrNull() ?: "未命名视频",
                coverUrl = normalizeBiliImageUrl(archive["cover"].string()),
                duration = parseDuration(archive["duration_text"]),
                playCount = parseCountText(archive["stat"].asObject()["play"].string()),
                author = author["name"].stringOrNull()
                    ?: user.uname.ifEmpty { "Bilibili 用户" },
                authorMid = author["mid"].long().takeIf { it != 0L } ?: user.mid,
                publishedAt = author["pub_ts"].long(),
            )
        }.take(pageSize)

        return DynamicPage(videos, data["has_more"].bool(), data["offset"].string())
    }

    // MARK: - 评论

    suspend fun comments(aid: Long, page: Int = 1, pageSize: Int = 20): CommentsPage {
        if (aid <= 0) return CommentsPage(emptyList(), 0)
        val data = session.send(
            "/x/v2/reply",
            params = mapOf(
                "type" to "1",
                "oid" to aid.toString(),
                "pn" to page.toString(),
                "ps" to pageSize.toString(),
                "sort" to "2",
            ),
        ).asObject()
        val items = data["replies"].asArray().map { row ->
            val member = row["member"].asObject()
            VideoComment(
                id = row["rpid"].long(),
                author = member["uname"].string(),
                avatar = normalizeBiliImageUrl(member["avatar"].string()),
                message = row["content"].asObject()["message"].string(),
                like = row["like"].long(),
                createdAt = row["ctime"].long(),
            )
        }
        return CommentsPage(items, data["page"].asObject()["count"].long())
    }

    // MARK: - 扫码登录

    suspend fun generateQrCode(): QrCode {
        val value = session.send(
            "/x/passport-login/web/qrcode/generate",
            base = BiliSession.PASSPORT,
            referer = "${BiliSession.PASSPORT}/login",
        ).asObject()
        return QrCode(value["url"].string(), value["qrcode_key"].string()).also {
            if (it.url.isBlank() || it.key.isBlank()) throw BiliError.Decode("未取得二维码，请重试")
        }
    }

    suspend fun pollQrCode(key: String) = LoginProtocol.qr(session.pollQrCode(key))

    // MARK: - 密码 / 短信登录
    //
    // 与扫码登录不同，这两种方式都要先完成人机验证（目前 B 站只下发极验），
    // 验证结果 validate / seccode 连同登录密钥 token 一起提交。

    /** 申请人机验证参数。 */
    suspend fun loginCaptcha(forVerification: Boolean = false): CaptchaChallenge {
        if (forVerification) {
            val data = LoginProtocol.checkedData(passportForm("/x/safecenter/captcha/pre", mapOf("source" to "risk")))
            return CaptchaChallenge(
                token = data["recaptcha_token"].string(),
                type = data["recaptcha_type"].string(),
                gt = data["gee_gt"].string(),
                challenge = data["gee_challenge"].string(),
            ).validated()
        }
        val data = session.send(
            "/x/passport-login/captcha",
            base = BiliSession.PASSPORT,
            params = mapOf("source" to "main_web"),
            referer = "${BiliSession.PASSPORT}/login",
        ).asObject()
        val geetest = data["geetest"].asObject()
        return CaptchaChallenge(
            token = data["token"].string(),
            type = data["type"].string(),
            gt = geetest["gt"].string(),
            challenge = geetest["challenge"].string(),
        ).validated()
    }

    private fun CaptchaChallenge.validated(): CaptchaChallenge {
        if (gt.isBlank() || challenge.isBlank() || token.isBlank()) {
            throw BiliError.Unsupported("当前验证方式需要使用 B 站网页登录")
        }
        return this
    }

    suspend fun loginKey(): LoginKey {
        val data = session.send(
            "/x/passport-login/web/key",
            base = BiliSession.PASSPORT,
            referer = "${BiliSession.PASSPORT}/login",
        ).asObject()
        return LoginKey(salt = data["hash"].string(), publicKey = data["key"].string())
    }

    /** 常用国家与地区（短信登录用）。 */
    suspend fun loginCountries(): List<Country> {
        val data = session.send(
            "/web/generic/country/list",
            base = BiliSession.PASSPORT,
            referer = "${BiliSession.PASSPORT}/login",
        ).asObject()
        return data["common"].asArray().map { row ->
            Country(id = row["id"].int(), name = row["cname"].string(), code = row["country_id"].string())
        }
    }

    /** 账号（手机号或邮箱）+ 密码登录。 */
    suspend fun loginWithPassword(
        username: String,
        password: String,
        captcha: CaptchaChallenge,
        validate: String,
        seccode: String,
    ): LoginResult {
        val key = loginKey()
        val encrypted = RsaEncrypt.encrypt(key.publicKey, key.salt + password)
        val json = passportForm(
            "/x/passport-login/web/login",
            form = mapOf(
                "username" to username,
                "password" to encrypted,
                "keep" to "0",
                "token" to captcha.token,
                "challenge" to captcha.challenge,
                "validate" to validate,
                "seccode" to seccode,
                "source" to "main_web",
                "go_url" to "https://www.bilibili.com",
            ),
        )
        return LoginProtocol.login(json)
    }

    /** 发送短信验证码，返回短信登录用的 captcha_key。 */
    suspend fun sendLoginSms(
        tel: String,
        cid: Int,
        captcha: CaptchaChallenge,
        validate: String,
        seccode: String,
    ): String {
        val json = passportForm(
            "/x/passport-login/web/sms/send",
            form = mapOf(
                "cid" to cid.toString(),
                "tel" to tel,
                "source" to "main_web",
                "token" to captcha.token,
                "challenge" to captcha.challenge,
                "validate" to validate,
                "seccode" to seccode,
            ),
        )
        return LoginProtocol.smsKey(json)
    }

    /** 手机号 + 短信验证码登录。 */
    suspend fun loginWithSms(tel: String, cid: Int, code: String, captchaKey: String): LoginResult {
        val json = passportForm(
            "/x/passport-login/web/login/sms",
            form = mapOf(
                "cid" to cid.toString(),
                "tel" to tel,
                "code" to code,
                "source" to "main_web",
                "captcha_key" to captchaKey,
                "go_url" to "https://www.bilibili.com",
                "keep" to "true",
            ),
        )
        return LoginProtocol.login(json)
    }

    private suspend fun passportForm(path: String, form: Map<String, String>) =
        session.postForm(path, form, base = BiliSession.PASSPORT, referer = "${BiliSession.PASSPORT}/login")

    suspend fun sendVerificationSms(
        phone: PhoneChallenge, captcha: CaptchaChallenge, validate: String, seccode: String,
    ): String = LoginProtocol.smsKey(passportForm(
        "/x/safecenter/common/sms/send",
        mapOf(
            "tmp_code" to phone.temporaryCode, "sms_type" to "loginTelCheck",
            "recaptcha_token" to captcha.token, "gee_challenge" to captcha.challenge,
            "gee_validate" to validate, "gee_seccode" to seccode,
        ),
    ))

    suspend fun verifyPhone(phone: PhoneChallenge, key: String, smsCode: String) {
        val data = LoginProtocol.checkedData(passportForm(
            "/x/safecenter/login/tel/verify",
            mapOf(
                "tmp_code" to phone.temporaryCode, "request_id" to phone.requestId,
                "captcha_key" to key, "code" to smsCode, "type" to "loginTelCheck", "source" to "risk",
            ),
        ))
        val code = data["code"].string().takeIf { it.isNotBlank() }
            ?: throw BiliError.Decode("未收到手机验证结果，请返回 B 站验证页继续")
        LoginProtocol.checkedData(passportForm(
            "/x/passport-login/web/exchange_cookie", mapOf("source" to "risk", "code" to code),
        ))
    }

    companion object {
        private const val METADATA_CACHE_TTL = 5 * 60 * 1000L
        private const val PAGE_CACHE_TTL = 10 * 60 * 1000L
        private val DISCOVER_TITLE_REGEX = Regex("发现\\s*《([^》]{1,80})》")
        private val MUSIC_ID_REGEX = Regex("\"music_id\"\\s*:\\s*\"([^\"]+)\"")
    }
}

/** UP 主搜索结果。复用 SearchPage 的分页结构。 */
data class UpUserItem(
    val mid: Long,
    val name: String,
    val sign: String,
    val fans: Long,
    val videos: Long,
    val avatar: String,
) {
    fun toUpUser(): UpUser = UpUser(mid, name, sign, fans, videos, avatar)
}
