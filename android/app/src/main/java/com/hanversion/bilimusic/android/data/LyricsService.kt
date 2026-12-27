package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.core.asArray
import com.hanversion.bilimusic.android.core.asObject
import com.hanversion.bilimusic.android.core.normalizeBiliImageUrl
import com.hanversion.bilimusic.android.core.readResponse
import com.hanversion.bilimusic.android.core.string
import com.hanversion.bilimusic.android.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max

private data class PlayerSubtitleItem(val lan: String, val lanDoc: String, val subtitleUrl: String)
private data class SubtitleContext(val bvid: String, val cid: Long, val subtitles: List<PlayerSubtitleItem>)

@Singleton
class LyricsService internal constructor(
    private val api: BiliApi,
    private val http: OkHttpClient,
) {
    @Inject constructor(api: BiliApi) : this(
        api, OkHttpClient.Builder().callTimeout(9, TimeUnit.SECONDS).build(),
    )

    private val results = ConcurrentHashMap<String, LyricResult>()
    private val subtitles = ConcurrentHashMap<String, SubtitleContext>()

    suspend fun lyric(track: Track): LyricResult? = withContext(Dispatchers.Default) {
        val key = track.playbackKey
        results[key]?.let { return@withContext it }

        val result = withTimeoutOrNull(15_000) {
            val official = withTimeoutOrNull(5_000) { officialSubtitle(track) }
            official ?: matchQQMusic(track)
        } ?: return@withContext null
        currentCoroutineContext().ensureActive()
        results.putIfAbsent(key, result) ?: result
    }

    fun clearCache(track: Track) {
        results.remove(track.playbackKey)
        subtitles.remove(track.playbackKey)
    }

    suspend fun searchCandidates(keyword: String, limit: Int = 10): List<LyricCandidate> {
        if (keyword.isBlank()) return emptyList()
        val json = fetchJson(mapOf("keyword" to keyword.trim(), "page" to "1", "limit" to limit.toString()))
        return LyricsProtocol.candidates(json)
    }

    suspend fun chooseCandidate(candidate: LyricCandidate, track: Track): LyricResult? =
        rememberChoice(track, candidateResult(candidate))

    suspend fun officialSubtitleOptions(track: Track): List<OfficialSubtitleOption> {
        val context = withTimeoutOrNull(6_000) { subtitleContext(track) } ?: return emptyList()
        return sortedSubtitles(context.subtitles).map { item ->
            OfficialSubtitleOption(
                id = subtitleOptionId(item, context.subtitles.indexOf(item)),
                label = item.lanDoc.ifEmpty { item.lan },
            )
        }
    }

    suspend fun chooseOfficialSubtitle(id: String, track: Track): LyricResult? =
        rememberChoice(track, withTimeoutOrNull(9_000) { officialSubtitle(track, id) })

    private suspend fun rememberChoice(track: Track, result: LyricResult?): LyricResult? {
        currentCoroutineContext().ensureActive()
        if (result != null) results[track.playbackKey] = result
        return result
    }

    private suspend fun matchQQMusic(track: Track): LyricResult? {
        val tried = mutableSetOf<String>()
        for (keyword in LyricsProtocol.queries(track.title)) {
            currentCoroutineContext().ensureActive()
            val candidates = searchCandidates(keyword)
                .filter { tried.add(it.id) }
                .map { it to score(it, track) }
                .filter { it.second > 0 }
                .sortedByDescending { it.second }
            for ((candidate, _) in candidates.take(3)) {
                candidateResult(candidate)?.let { return it }
            }
        }
        return null
    }

    private fun score(candidate: LyricCandidate, track: Track): Double {
        val target = LyricsProtocol.normalize(LyricsProtocol.cleanTitle(track.title))
        val found = LyricsProtocol.normalize(candidate.trackName)
        if (target.isEmpty() || found.isEmpty()) return 0.0

        if (track.duration > 0 && candidate.duration > 0 &&
            abs(track.duration - candidate.duration) > (track.duration * 0.08).coerceIn(8.0, 30.0)
        ) return 0.0

        var score = 0.0
        if (found == target) {
            score += 12
        } else if (found.contains(target) || target.contains(found)) {
            score += 7
        } else {
            val ratio = similarity(target, found)
            if (ratio < 0.62) return 0.0
            score += ratio * 6
        }

        val artistKey = LyricsProtocol.normalize(track.artist)
        val candidateArtist = LyricsProtocol.normalize(candidate.artistName)
        if (artistKey.isNotEmpty() && candidateArtist.isNotEmpty()) {
            if (candidateArtist.contains(artistKey) || artistKey.contains(candidateArtist)) {
                score += 4
            }
        }
        score += similarity(artistKey, candidateArtist) * 2

        if (track.duration > 0 && candidate.duration > 0) {
            val delta = abs(track.duration - candidate.duration)
            if (delta <= 8) score += 3 else if (delta <= 20) score += 1
        }
        return score
    }

    private fun similarity(lhs: String, rhs: String): Double {
        if (lhs.isEmpty() || rhs.isEmpty()) return 0.0
        val a = lhs.toList()
        val b = rhs.toList()
        var previous = IntArray(b.size + 1) { it }
        var current = IntArray(b.size + 1)
        for (i in 1..a.size) {
            current[0] = i
            for (j in 1..b.size) {
                current[j] = if (a[i - 1] == b[j - 1]) {
                    previous[j - 1]
                } else {
                    minOf(previous[j - 1], previous[j], current[j - 1]) + 1
                }
            }
            val swap = previous
            previous = current
            current = swap
        }
        val distance = previous[b.size].toDouble()
        return 1 - distance / max(a.size, b.size).toDouble()
    }

    private suspend fun candidateResult(candidate: LyricCandidate): LyricResult? {
        val json = fetchJson(mapOf("id" to candidate.id, "format" to "lrc"))
        val content = LyricsProtocol.content(json) ?: return null
        return LrcParser.result(content, candidate)
    }

    private suspend fun fetchJson(params: Map<String, String>): JsonObject {
        val url = LyricsProtocol.endpoint.toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
            addQueryParameter("type", "json")
        }.build()
        return http.newCall(Request.Builder().url(url).build()).readResponse { response ->
            if (!response.isSuccessful) throw BiliError.Transport("HTTP ${response.code}")
            val text = response.body?.string().orEmpty()
            Json.parseToJsonElement(text) as? JsonObject ?: throw BiliError.Decode("歌词服务响应异常")
        }
    }

    private suspend fun subtitleContext(track: Track): SubtitleContext? {
        if (!track.hasVideo) return null
        val key = track.playbackKey
        subtitles[key]?.let { return it }
        val bvid = track.playableBvid
        if (bvid.isBlank()) return null
        val cid = track.cid?.toLongOrNull()?.takeIf { it > 0 } ?: run {
            val detail = optionalRequest { api.detail(bvid) } ?: return null
            detail.cidForPage(track.pageNumber) ?: return null
        }
        val data = optionalRequest {
            api.session.sendSigned(
                "/x/player/wbi/v2",
                mapOf("bvid" to bvid, "cid" to cid.toString(), "isGaiaAvoided" to "false", "web_location" to "1315873"),
                referer = "https://www.bilibili.com/video/$bvid",
            ).asObject()
        } ?: return null
        val items = data["subtitle"].asObject()["subtitles"].asArray().mapNotNull { row ->
            val url = row["subtitle_url"].string()
            if (url.isBlank()) return@mapNotNull null
            PlayerSubtitleItem(row["lan"].string(), row["lan_doc"].string(), url)
        }.distinct()
        currentCoroutineContext().ensureActive()
        return SubtitleContext(bvid, cid, items).also { subtitles[key] = it }
    }

    private suspend fun officialSubtitle(track: Track, optionId: String? = null): LyricResult? {
        val context = subtitleContext(track) ?: return null
        for (item in sortedSubtitles(context.subtitles)) {
            val id = subtitleOptionId(item, context.subtitles.indexOf(item))
            if (optionId != null && optionId != id) continue
            val file = optionalRequest {
                api.session.sendRaw(normalizeBiliImageUrl(item.subtitleUrl), referer = "https://www.bilibili.com")
            } ?: continue
            val lines = file.asObject()["body"].asArray().mapNotNull { row ->
                val text = LrcParser.cleanLine(row["content"].string())
                val from = row["from"].string().toDoubleOrNull() ?: return@mapNotNull null
                if (text.isEmpty() || !from.isFinite() || from < 0) return@mapNotNull null
                LyricLine(from, text)
            }
            if (lines.isEmpty() || (optionId == null && LrcParser.isPlaceholder(lines))) continue
            return LyricResult(
                lines = LrcParser.ordered(lines),
                synced = true,
                instrumental = false,
                trackName = track.title,
                artistName = track.artist,
                sourceId = "bili-subtitle-v2:${context.bvid}:${context.cid}:$id",
            )
        }
        return null
    }

    private suspend fun <T> optionalRequest(block: suspend () -> T): T? = try {
        block()
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        null
    }

    private fun sortedSubtitles(subtitles: List<PlayerSubtitleItem>): List<PlayerSubtitleItem> =
        subtitles.withIndex()
            .sortedWith(
                compareBy<IndexedValue<PlayerSubtitleItem>> { preference(it.value) }
                    .thenBy { it.index },
            )
            .map { it.value }

    /** 简体中文 > 中文 > 日文 > 英文 > 其它。 */
    private fun preference(item: PlayerSubtitleItem): Int {
        val key = "${item.lan} ${item.lanDoc}".lowercase()
        return when {
            key.contains("zh-hans") || key.contains("简体") -> 0
            key.contains("zh") || key.contains("中文") || key.contains("chinese") -> 1
            key.contains("ja") || key.contains("jp") || key.contains("日文") || key.contains("日语") -> 2
            key.contains("en") || key.contains("英文") || key.contains("english") -> 3
            else -> 4
        }
    }

    private fun subtitleOptionId(item: PlayerSubtitleItem, index: Int): String {
        val basis = "${item.subtitleUrl}:${item.lan}"
        var hash = 5381L
        for (scalar in basis) {
            hash = ((hash shl 5) + hash) + scalar.code
        }
        return "$index:${kotlin.math.abs(hash)}"
    }

}
