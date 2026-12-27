package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.asArray
import com.hanversion.bilimusic.android.core.asObject
import com.hanversion.bilimusic.android.core.double
import com.hanversion.bilimusic.android.core.readBundledJson
import com.hanversion.bilimusic.android.core.string
import com.hanversion.bilimusic.android.core.stripHtml
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer
import kotlin.math.roundToLong

data class LyricLine(val time: Double, val text: String) {
    val positionMs get() = (time * 1000).roundToLong()
}

data class LyricResult(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val instrumental: Boolean,
    val trackName: String,
    val artistName: String,
    val sourceId: String,
) {
    fun activeLineAt(positionMs: Long): Int {
        if (!synced || positionMs < 0L) return -1
        var low = 0
        var high = lines.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (lines[middle].positionMs <= positionMs) low = middle + 1 else high = middle
        }
        return low - 1
    }
}

data class LyricCandidate(
    val id: String,
    val trackName: String,
    val artistName: String,
    val albumName: String,
    val duration: Double,
    val image: String,
)

data class OfficialSubtitleOption(val id: String, val label: String)

@Serializable
private data class LyricsRules(
    val endpoint: String,
    val missingJpegDot: String,
    val searchPaths: List<String>,
    val lyricPaths: List<String>,
    val timeTag: String,
    val metaTag: String,
    val quotedTitle: String,
    val noise: String,
    val cleanTitle: List<String>,
)

private val rules by lazy { readBundledJson<LyricsRules>("lyrics-rules.json") }

internal object LyricsProtocol {
    val endpoint get() = rules.endpoint
    private val missingJpegDot = Regex(rules.missingJpegDot)

    private fun JsonObject.field(path: String): JsonElement? =
        path.split('.').fold(this as JsonElement?) { parent, key -> parent.asObject()[key] }

    fun candidates(json: JsonObject): List<LyricCandidate> {
        val rows = rules.searchPaths.firstNotNullOfOrNull { json.field(it) as? JsonArray }
        return rows.asArray().mapNotNull { row ->
            val name = row["name"].string().trim()
            val id = row["id"].string().trim()
            if (name.isEmpty() || id.isEmpty()) return@mapNotNull null
            val singers = row["singer"]
            LyricCandidate(
                id = id,
                trackName = name,
                artistName = if (singers is JsonArray) {
                    singers.map { it.string() }.filter { it.isNotBlank() }.joinToString(" / ")
                } else singers.string(),
                albumName = row["album"].string(),
                duration = row["duration"].double(),
                image = missingJpegDot.replace(row["image"].string(), "$1.$2"),
            )
        }.distinctBy { it.id }
    }

    fun content(json: JsonObject): String? {
        if ("code" in json && json["code"].string() != "1") return null
        return rules.lyricPaths.firstNotNullOfOrNull {
            (json.field(it) as? JsonPrimitive)?.takeIf { field -> field.isString }?.content?.takeIf(String::isNotBlank)
        } ?: json["message"].string().takeIf(LrcParser::hasTimeTag)
    }

    private val titleFilters = rules.cleanTitle.map(::Regex)
    private val quotedTitle = Regex(rules.quotedTitle)
    private val noise = Regex(rules.noise)
    private val separators = Regex("[【】\\[\\]()（）\\-–—_|/\\\\·•～~「」『』\"'`*:：，,;；]")
    private val idLike = Regex("^(av|bv)[\\da-z]+$", RegexOption.IGNORE_CASE)
    private val nonWord = Regex("[^\\p{L}\\p{N}]")

    fun normalize(value: String) = nonWord.replace(value.lowercase(), "")

    private fun cleanSegment(raw: String) = titleFilters.fold(raw) { text, filter ->
        filter.replace(text, " ")
    }.trim()

    fun cleanTitle(raw: String): String {
        val title = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        return cleanSegment(quotedTitle.replace(title, " $1 ")).ifEmpty { raw.trim().take(40) }
    }

    fun queries(raw: String): List<String> {
        val title = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val cleaned = cleanTitle(raw)
        val parts = separators.split(quotedTitle.replace(title, " $1 ")).map(::cleanSegment)
        val quotes = quotedTitle.findAll(title).map { cleanSegment(it.groupValues[1]) }
        return (quotes + parts.filterNot(noise::containsMatchIn) + cleaned + cleaned.split(' ').filterNot(noise::containsMatchIn))
            .filter { it.isNotBlank() && !idLike.matches(it) && (it.length > 1 || it == cleaned) }
            .distinctBy(::normalize)
            .take(8)
            .toList()
    }
}

object LrcParser {
    private val timeTag = Regex(rules.timeTag)
    private val metaTag = Regex(rules.metaTag)
    private val musicNotes = Regex("[♪♫♬♩♭♮♯]+")
    private val instrumental = Regex("(?i)^(?:纯音乐|純音樂|instrumental)(?:[，,。 ]*请欣赏)?[。.！!]*$")
    private val placeholder = Regex("(?i)^(?:音乐|音樂|纯音乐|純音樂|背景音乐|背景音樂|歌曲|演奏|music|bgm|instrumental)+$")

    internal fun hasTimeTag(text: String) = timeTag.containsMatchIn(text)

    fun cleanLine(raw: String) = musicNotes.replace(stripHtml(raw), "").trim().removePrefix("\uFEFF").trim()

    fun parse(lrc: String): List<LyricLine> {
        val lines = mutableListOf<LyricLine>()
        val plain = mutableListOf<LyricLine>()
        for (raw in lrc.lineSequence()) {
            val text = cleanLine(timeTag.replace(raw, ""))
            if (text.isEmpty() || metaTag.containsMatchIn(text)) continue
            val tags = timeTag.findAll(raw).toList()
            if (tags.isEmpty()) {
                plain += LyricLine(-1.0, text)
                continue
            }
            for (tag in tags) {
                val (minutes, seconds, fraction) = tag.destructured
                val milliseconds = minutes.toLong() * 60_000 + seconds.toLong() * 1000 +
                    fraction.padEnd(3, '0').toLong()
                lines += LyricLine(milliseconds / 1000.0, text)
            }
        }
        return if (lines.isEmpty()) plain else ordered(lines)
    }

    internal fun ordered(lines: List<LyricLine>): List<LyricLine> =
        lines.groupBy { it.time }.toSortedMap().map { (time, group) ->
            LyricLine(time, group.map { it.text }.distinct().joinToString("\n"))
        }

    internal fun result(lrc: String, candidate: LyricCandidate): LyricResult? {
        val lines = parse(lrc)
        if (lines.isEmpty()) return null
        val instrumentalOnly = lines.all { instrumental.matches(it.text) }
        return LyricResult(
            lines = if (instrumentalOnly) emptyList() else lines,
            synced = !instrumentalOnly && lines.first().time >= 0,
            instrumental = instrumentalOnly,
            trackName = candidate.trackName,
            artistName = candidate.artistName,
            sourceId = "oiapi:${candidate.id}",
        )
    }

    internal fun isPlaceholder(lines: List<LyricLine>): Boolean {
        val count = lines.count { placeholder.matches(LyricsProtocol.normalize(it.text)) }
        return count > 0 && (count == lines.size || (count >= 3 && count >= lines.size * 0.35))
    }
}
