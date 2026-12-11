package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.core.BiliSession
import com.hanversion.bilimusic.android.core.asArray
import com.hanversion.bilimusic.android.core.asObject
import com.hanversion.bilimusic.android.core.double
import com.hanversion.bilimusic.android.core.normalizeBiliImageUrl
import com.hanversion.bilimusic.android.core.string
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.model.VideoDetail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class LyricLine(val time: Double, val text: String)

data class LyricResult(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val instrumental: Boolean,
    val trackName: String,
    val artistName: String,
    val sourceId: String,
)

data class LyricCandidate(
    val id: String,
    val trackName: String,
    val artistName: String,
    val albumName: String,
    val duration: Double,
    val image: String,
)

data class OfficialSubtitleOption(val id: String, val label: String)

private data class PlayerSubtitleItem(val lan: String, val lanDoc: String, val subtitleUrl: String)

private data class SubtitleLine(val from: Double, val to: Double, val content: String)

private data class SubtitleContext(val bvid: String, val cid: Long, val subtitles: List<PlayerSubtitleItem>)

private data class OfficialSubtitle(val lines: List<SubtitleLine>, val lang: String, val sourceId: String)

private data class CacheEntry<T>(val at: Long, val value: T)

/**
 * 歌词服务。
 *
 * 数据源：OIAPI QQ Music Lyric（搜索候选 + LRC），以及 B站官方视频字幕。
 * B站视频标题会被清洗成更适合歌词检索的关键词，再按候选评分择优。
 */
@Singleton
class LyricsService @Inject constructor(
    private val session: BiliSession,
    private val api: BiliApi,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val resultCache = ConcurrentHashMap<String, CacheEntry<LyricResult?>>()
    private val subtitleContextCache = ConcurrentHashMap<String, CacheEntry<SubtitleContext?>>()
    private val subtitleFileCache = ConcurrentHashMap<String, List<SubtitleLine>>()

    // MARK: - 对外接口

    suspend fun lyric(track: Track): LyricResult? {
        val key = cacheKey(track)
        resultCache[key]?.let { return it.value }

        // 官方字幕优先（更贴合视频本身），失败再查 QQ 音乐。
        val subtitle = officialSubtitle(track)
        val result = if (subtitle != null) {
            LyricResult(
                lines = subtitle.lines.map { LyricLine(it.from, it.content) },
                synced = true,
                instrumental = false,
                trackName = track.title,
                artistName = track.artist,
                sourceId = subtitle.sourceId,
            )
        } else {
            matchQQMusic(track)
        }
        resultCache[key] = CacheEntry(System.currentTimeMillis(), result)
        return result
    }

    fun clearCache(track: Track) {
        resultCache.remove(cacheKey(track))
    }

    suspend fun searchCandidates(keyword: String, limit: Int = 10): List<LyricCandidate> {
        if (keyword.trim().isEmpty()) return emptyList()
        val json = fetchJson(OIAPI, mapOf("keyword" to keyword, "page" to "1", "limit" to limit.toString(), "type" to "json"))
            ?: return emptyList()
        return json["data"].asArray().mapNotNull { row ->
            val name = row["name"].string()
            if (name.isEmpty()) return@mapNotNull null
            val id = row["id"].string()
            if (id.isEmpty()) return@mapNotNull null
            val singers = (row["singer"] as? kotlinx.serialization.json.JsonArray)
                ?.map { it.string() } ?: emptyList()
            LyricCandidate(
                id = id,
                trackName = name,
                artistName = singers.joinToString(" / "),
                albumName = row["album"].string(),
                duration = row["duration"].string().toDoubleOrNull() ?: 0.0,
                image = row["image"].string(),
            )
        }
    }

    suspend fun chooseCandidate(candidate: LyricCandidate, track: Track): LyricResult? {
        val lrc = fetchLyricContent(candidate.id) ?: return null
        val lines = parseLrc(lrc)
        val result = LyricResult(
            lines = lines,
            synced = lines.isNotEmpty() && lines.all { it.time >= 0 },
            instrumental = lines.isEmpty() && lrc.contains("纯音乐"),
            trackName = candidate.trackName,
            artistName = candidate.artistName,
            sourceId = "oiapi:${candidate.id}",
        )
        resultCache[cacheKey(track)] = CacheEntry(System.currentTimeMillis(), result)
        return result
    }

    suspend fun officialSubtitleOptions(track: Track): List<OfficialSubtitleOption> {
        val context = subtitleContext(track) ?: return emptyList()
        return sortedSubtitles(context.subtitles).map { item ->
            val index = context.subtitles.indexOf(item)
            OfficialSubtitleOption(
                id = subtitleOptionId(item, index),
                label = item.lanDoc.ifEmpty { item.lan },
            )
        }
    }

    suspend fun chooseOfficialSubtitle(id: String, track: Track): LyricResult? {
        val subtitle = officialSubtitle(track, optionId = id) ?: return null
        val result = LyricResult(
            lines = subtitle.lines.map { LyricLine(it.from, it.content) },
            synced = true,
            instrumental = false,
            trackName = track.title,
            artistName = track.artist,
            sourceId = subtitle.sourceId,
        )
        resultCache[cacheKey(track)] = CacheEntry(System.currentTimeMillis(), result)
        return result
    }

    // MARK: - QQ 音乐匹配

    private suspend fun matchQQMusic(track: Track): LyricResult? {
        for (keyword in queryCandidates(track.title)) {
            val candidates = searchCandidates(keyword, limit = 10)
            if (candidates.isEmpty()) continue

            val scored = candidates
                .map { it to score(it, track) }
                .sortedByDescending { it.second }

            for ((candidate, candidateScore) in scored) {
                if (candidateScore <= 0) continue
                val lrc = fetchLyricContent(candidate.id) ?: continue
                val lines = parseLrc(lrc)
                if (lines.isEmpty()) continue
                return LyricResult(
                    lines = lines,
                    synced = lines.all { it.time >= 0 },
                    instrumental = false,
                    trackName = candidate.trackName,
                    artistName = candidate.artistName,
                    sourceId = "oiapi:${candidate.id}",
                )
            }
        }
        return null
    }

    /** 候选打分：曲名相似度为主，歌手与时长作为加权与过滤条件。 */
    private fun score(candidate: LyricCandidate, track: Track): Double {
        val target = normalizeForCompare(cleanTitle(track.title))
        val found = normalizeForCompare(candidate.trackName)
        if (target.isEmpty() || found.isEmpty()) return 0.0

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

        // 歌手：UP 主名往往就是歌手，命中显著加分。
        val artistKey = normalizeForCompare(track.artist)
        val candidateArtist = normalizeForCompare(candidate.artistName)
        if (artistKey.isNotEmpty() && candidateArtist.isNotEmpty()) {
            if (candidateArtist.contains(artistKey) || artistKey.contains(candidateArtist)) {
                score += 4
            }
        }
        score += similarity(artistKey, candidateArtist) * 2

        // 时长接近（±8 秒）说明大概率同版本。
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

    // MARK: - OIAPI

    private suspend fun fetchLyricContent(id: String): String? {
        val json = fetchJson(OIAPI, mapOf("id" to id, "format" to "lrc", "type" to "json")) ?: return null
        json["content"].string().takeIf { it.isNotEmpty() }?.let { return it }
        json["conteng"].string().takeIf { it.isNotEmpty() }?.let { return it }
        json["data"].string().takeIf { it.isNotEmpty() }?.let { return it }
        val payload = json["data"].asObject()
        payload["content"].string().takeIf { it.isNotEmpty() }?.let { return it }
        payload["conteng"].string().takeIf { it.isNotEmpty() }?.let { return it }
        // 部分返回把歌词放在 message 里。
        json["message"].string().takeIf { it.contains("[") }?.let { return it }
        return null
    }

    private suspend fun fetchJson(url: String, params: Map<String, String>): JsonObject? =
        withContext(Dispatchers.IO) {
            val parsed = url.toHttpUrlOrNull() ?: return@withContext null
            val finalUrl = parsed.newBuilder()
                .apply { params.forEach { (key, value) -> addQueryParameter(key, value) } }
                .build()
            runCatching {
                http.newCall(Request.Builder().url(finalUrl).build()).execute().use { response ->
                    val text = response.body?.string() ?: return@use null
                    Json.parseToJsonElement(text).asObject()
                }
            }.getOrNull()
        }

    // MARK: - LRC 解析

    /** 同时支持一行多时间戳与 `[mm:ss.xx]` 毫秒补位。 */
    fun parseLrc(lrc: String): List<LyricLine> = LrcParser.parse(lrc)

    // MARK: - B站官方字幕

    private suspend fun subtitleContext(track: Track): SubtitleContext? {
        val bvid = track.bvid.ifEmpty { track.id }
        if (bvid.isEmpty()) return null
        val pageNumber = pageNumber(track)
        val key = "$bvid:${track.cid ?: ""}-p${pageNumber ?: 0}"
        subtitleContextCache[key]?.let { return it.value }

        var result: SubtitleContext? = null
        val detail = runCatching { api.detail(bvid) }.getOrNull()
        if (detail != null) {
            for (cid in candidateCids(track, detail, pageNumber)) {
                val subtitles = runCatching { playerSubtitles(bvid, cid) }.getOrNull()
                if (!subtitles.isNullOrEmpty()) {
                    result = SubtitleContext(bvid, cid, subtitles)
                    break
                }
            }
        }
        subtitleContextCache[key] = CacheEntry(System.currentTimeMillis(), result)
        return result
    }

    private fun candidateCids(track: Track, detail: VideoDetail, pageNumber: Int?): List<Long> {
        val cid = track.cid?.toLongOrNull()
        if (cid != null && cid > 0) return listOf(cid)
        if (detail.pages.size > 1) {
            if (pageNumber != null) {
                detail.pages.firstOrNull { it.page == pageNumber }?.let { return listOf(it.cid) }
            }
            return detail.pages.map { it.cid }
        }
        return listOf(detail.cid) + detail.pages.map { it.cid }
    }

    private fun pageNumber(track: Track): Int? {
        if (track.videoUrl.isNotEmpty()) {
            val p = track.videoUrl.substringAfter("?p=", "").substringBefore("&").toIntOrNull()
            if (p != null && p > 0) return p
        }
        return PAGE_SUFFIX.find(track.id)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private suspend fun playerSubtitles(bvid: String, cid: Long): List<PlayerSubtitleItem> {
        val query = session.signedQuery(
            mapOf(
                "bvid" to bvid,
                "cid" to cid.toString(),
                "isGaiaAvoided" to "false",
                "web_location" to "1315873",
            ),
        )
        val url = "${BiliSession.API}/x/player/wbi/v2?$query"
        val json = withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Referer", "https://www.bilibili.com/video/$bvid")
                .build()
            runCatching {
                session.client.newCall(request).execute().use { response ->
                    val text = response.body?.string() ?: return@use null
                    Json.parseToJsonElement(text).asObject()["data"].asObject()
                }
            }.getOrNull()
        } ?: return emptyList()

        val subtitle = json["subtitle"].asObject()
        return subtitle["subtitles"].asArray().mapNotNull { row ->
            val subtitleUrl = row["subtitle_url"].string()
            if (subtitleUrl.isEmpty()) return@mapNotNull null
            PlayerSubtitleItem(
                lan = row["lan"].string(),
                lanDoc = row["lan_doc"].string(),
                subtitleUrl = subtitleUrl,
            )
        }
    }

    private suspend fun officialSubtitle(track: Track, optionId: String? = null): OfficialSubtitle? {
        val context = subtitleContext(track) ?: return null

        val ordered = if (optionId != null) {
            context.subtitles.mapIndexedNotNull { index, item ->
                if (subtitleOptionId(item, index) == optionId) item to index else null
            }
        } else {
            sortedSubtitles(context.subtitles).map { item ->
                item to context.subtitles.indexOf(item)
            }
        }

        for ((item, index) in ordered) {
            val lines = runCatching { subtitleFile(item.subtitleUrl) }.getOrNull()
            if (lines == null) {
                if (optionId != null) return null
                continue
            }
            val usable = lines.filter { it.content.isNotEmpty() }
            if (usable.isEmpty()) continue
            return OfficialSubtitle(
                lines = usable,
                lang = item.lanDoc.ifEmpty { item.lan },
                sourceId = "bili-subtitle-v2:${context.bvid}:${context.cid}:${subtitleOptionId(item, index)}",
            )
        }
        return null
    }

    private suspend fun subtitleFile(urlString: String): List<SubtitleLine> {
        val normalized = normalizeBiliImageUrl(urlString)
        subtitleFileCache[normalized]?.let { return it }

        val json = withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(normalized)
                .header("Referer", "https://www.bilibili.com")
                .build()
            runCatching {
                session.client.newCall(request).execute().use { response ->
                    val text = response.body?.string() ?: return@use null
                    Json.parseToJsonElement(text).asObject()
                }
            }.getOrNull()
        } ?: throw BiliError.Decode("字幕文件解析失败")

        val body = json["body"].asArray().mapNotNull { row ->
            val content = row["content"].string()
            if (content.isEmpty()) return@mapNotNull null
            SubtitleLine(row["from"].double(), row["to"].double(), content)
        }
        subtitleFileCache[normalized] = body
        return body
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

    // MARK: - 标题清洗
    //
    // 与 Electron 端 `src/services/lyrics.ts` 保持一致：先归一化，
    // 去掉「发现《》」引用与噪声词，再切出短查询串。

    fun cleanTitle(raw: String): String {
        if (raw.isEmpty()) return ""
        var text = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        text = CJK_QUOTE.replace(text, " $1 ")
        // 括号内是噪声词时整块丢弃，否则保留内容。
        text = BRACKET.replace(text, " $1 ")
        val cleaned = cleanSegment(text)
        if (cleaned.isEmpty()) return raw.trim().take(40)
        return cleaned
    }

    private fun cleanSegment(raw: String): String {
        if (raw.isEmpty()) return ""
        var text = raw
        text = LEADING_TRACK_NO.replace(text, " ")
        text = HASHTAG.replace(text, " ")
        text = EMOJI.replace(text, " ")
        text = PUNCTUATION.replace(text, " ")
        text = CJK_NOISE.replace(text, " ")
        text = LATIN_NOISE.replace(text, " ")
        text = COUNT_NOISE.replace(text, " ")
        text = SEPARATORS.replace(text, " ")
        return WHITESPACE.replace(text, " ").trim()
    }

    /** 生成查询候选：引用标题、片段、清洗后的整串，以及其中的关键词。 */
    private fun queryCandidates(raw: String): List<String> {
        val out = mutableListOf<String>()
        fun push(value: String) {
            val trimmed = WHITESPACE.replace(value, " ").trim()
            if (trimmed.length < 2) return
            val key = normalizeForCompare(trimmed)
            if (out.any { normalizeForCompare(it) == key }) return
            out.add(trimmed)
        }

        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val quoted = CJK_QUOTE.findAll(normalized)
            .mapNotNull { it.groupValues.getOrNull(1)?.let(::cleanSegment) }
            .toList()

        for (title in quoted) {
            push(title)
            push(cleanTitle(raw))
        }

        for (part in SPLIT_CHARS.split(normalized)) {
            val cleaned = cleanSegment(part)
            if (cleaned.isEmpty() || NOISE.containsMatchIn(cleaned)) continue
            push(cleaned)
        }

        push(cleanTitle(raw))
        for (token in cleanTitle(raw).split(" ")) {
            if (token.length <= 1 || NOISE.containsMatchIn(token)) continue
            push(token)
        }

        return out.filterNot { ID_LIKE.matches(it) }.take(8)
    }

    private fun normalizeForCompare(value: String): String = NON_WORD.replace(value.lowercase(), "")

    private fun cacheKey(track: Track): String = "${track.id}:${track.bvid}:${track.cid ?: ""}:${track.title}"

    private companion object {
        const val OIAPI = "https://www.oiapi.net/api/QQMusicLyric"

        val PAGE_SUFFIX = Regex("-p(\\d+)$")

        val NOISE = Regex(
            "(official|lyrics?|audio|video|m/?v|hd|4k|8k|live|cover|remix|remaster|reimagined|suno|" +
                "feat\\.?|ft\\.?|prod\\.?|demo|hi-?res|ost|bgm|歌词|动态歌词|高音质|无损|纯享|完整版|官方|" +
                "现场|翻唱|翻自|改编|原唱|伴奏|钢琴版|弹唱|直播|街唱|试听|修复|重制|超清|字幕|珍藏|节目|" +
                "片段|合集|歌单|循环|精选|盘点|排行|榜单|小时|分钟|首|教学|讲解)",
            RegexOption.IGNORE_CASE,
        )
        val CJK_NOISE = Regex(
            "(官方版|官方MV|官方音频|官方|现场版|现场|完整版|纯享版|纯享|高音质|无损音质|无损|动态歌词|" +
                "歌词版|超清|修复版|高清修复|重制版|中日字幕|双语字幕|字幕|试听|伴奏|钢琴版|翻唱|翻自|改编|" +
                "原唱|纯音乐|直播弹唱|弹唱|街唱|男声|女声|原调|弱混|珍藏|教学|讲解|课程|合集|歌单|循环|精选|" +
                "盘点|排行榜|榜单|一小时|小时|分钟|首|后台播放|附下载地址|下载地址)",
        )
        val LATIN_NOISE = Regex(
            "\\b(official|lyrics?|audio|video|m/?v|mv|hd|4k|8k|live|cover|remix|remaster(?:ed)?|" +
                "reimagined|suno|hi-?res|ost|bgm)\\b",
            RegexOption.IGNORE_CASE,
        )
        val SEPARATORS = Regex("[-–—_|/\\\\·•～~「」『』\"'`*:：，,;；]")
        val SPLIT_CHARS = Regex("[【】\\[\\]()（）\\-–—_|/\\\\·•～~「」『』\"'`*:：，,;；]")
        val EMOJI = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2190}-\\x{21FF}\\x{2B00}-\\x{2BFF}]")
        val CJK_QUOTE = Regex("[《<]([^》>]+)[》>]")
        val BRACKET = Regex("[【\\[(（]([^】\\])）]*)[】\\])）]")
        val LEADING_TRACK_NO = Regex("^(?:p\\s*)?\\d{1,4}\\s*(?:[.)、．:：-]|集|首)\\s*", RegexOption.IGNORE_CASE)
        val HASHTAG = Regex("#[^\\s#]+")
        val PUNCTUATION = Regex("[!！?？.。]+")
        val COUNT_NOISE = Regex("\\b\\d+\\s*(?:首|小时|分钟|mins?|hours?)\\b", RegexOption.IGNORE_CASE)
        val WHITESPACE = Regex("\\s+")
        val NON_WORD = Regex("[^0-9a-z\\u4e00-\\u9fa5]")
        val ID_LIKE = Regex("^(av|bv)[\\da-z]+$", RegexOption.IGNORE_CASE)
    }
}

/** LRC 解析器。独立成对象，便于单元测试。 */
object LrcParser {
    private val TIME_TAG = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    private val META_PREFIXES = listOf("ti:", "ar:", "al:", "by:", "offset:", "kana:", "tool:", "length:")

    fun parse(lrc: String): List<LyricLine> {
        val lines = mutableListOf<LyricLine>()
        for (rawLine in lrc.split("\n")) {
            val matches = TIME_TAG.findAll(rawLine).toList()
            if (matches.isEmpty()) continue

            val times = matches.mapNotNull { match ->
                val minutes = match.groupValues[1].toDoubleOrNull() ?: return@mapNotNull null
                val seconds = match.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
                val fractionRaw = match.groupValues[3]
                // `[mm:ss.xx]` 两位是百分秒，右侧补零到三位才是毫秒（与 Electron 端 padEnd 一致）。
                val fraction = if (fractionRaw.isEmpty()) {
                    0.0
                } else {
                    (fractionRaw.padEnd(3, '0').take(3).toDoubleOrNull() ?: 0.0) / 1000
                }
                minutes * 60 + seconds + fraction
            }
            if (times.isEmpty()) continue

            val text = TIME_TAG.replace(rawLine, "").trim()
            if (text.isEmpty()) continue
            if (META_PREFIXES.any { text.lowercase().startsWith(it) }) continue

            times.forEach { lines.add(LyricLine(it, text)) }
        }
        return lines.sortedBy { it.time }
    }
}
