package com.hanversion.bilimusic.android.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * B 站接口返回的是高度动态的 JSON，这里提供一组宽容的取值函数，
 * 语义与 Apple 端 `BiliAPI.swift` 里的 `dict` / `array` / `int` / `string` 一致。
 */

private val EMPTY_OBJECT = JsonObject(emptyMap())

internal inline fun <reified T> readBundledJson(fileName: String): T {
    val stream = checkNotNull(Json::class.java.getResourceAsStream("/$fileName")) { "Missing $fileName" }
    return Json.decodeFromString<T>(stream.bufferedReader().use { it.readText() })
}

fun JsonElement?.asObject(): JsonObject = this as? JsonObject ?: EMPTY_OBJECT

fun JsonElement?.asArray(): List<JsonObject> =
    (this as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

fun JsonElement?.string(): String {
    val primitive = this as? JsonPrimitive ?: return ""
    if (primitive is JsonNull) return ""
    return primitive.content
}

fun JsonElement?.stringOrNull(): String? = string().takeIf { it.isNotEmpty() }

fun JsonElement?.long(): Long {
    val text = string()
    return text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong() ?: 0L
}

fun JsonElement?.int(): Int = long().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

fun JsonElement?.double(): Double = string().toDoubleOrNull() ?: 0.0

fun JsonElement?.bool(): Boolean {
    val text = string()
    return text.equals("true", ignoreCase = true) || text == "1"
}

fun JsonObject.child(key: String): JsonElement? = this[key]

/** 时长可能是 `12:34`、`1:02:33` 或秒数。 */
fun parseDuration(value: JsonElement?): Double {
    val text = value.string()
    if (text.contains(":")) {
        val parts = text.split(":").mapNotNull { it.trim().toDoubleOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0.0
        }
    }
    return value.double()
}

/** 动态接口里的播放量是 `12.3万` 这样的文本。 */
fun parseCountText(text: String): Long {
    val trimmed = text.trim()
    return when {
        trimmed.endsWith("万") -> ((trimmed.dropLast(1).toDoubleOrNull() ?: 0.0) * 10_000).toLong()
        trimmed.endsWith("亿") -> ((trimmed.dropLast(1).toDoubleOrNull() ?: 0.0) * 100_000_000).toLong()
        else -> trimmed.toLongOrNull() ?: 0L
    }
}

private val htmlTagRegex = Regex("<[^>]+>")

fun stripHtml(value: String): String = htmlTagRegex.replace(value, "")
    .replace("&amp;", "&")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")

/** B 站图片地址统一转 https：http:// 的 hdslb 图在部分环境下会加载失败。 */
fun normalizeBiliImageUrl(url: String): String {
    if (url.isEmpty()) return ""
    return when {
        url.startsWith("https://") -> url
        url.startsWith("http://") -> "https://" + url.removePrefix("http://")
        url.startsWith("//") -> "https:$url"
        else -> "https:$url"
    }
}

/** `3:07` / `1:02:33`，未知时长返回 `--:--`。 */
fun formatTimecode(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0) return "--:--"
    val total = seconds.toLong()
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format(java.util.Locale.US, "%d:%02d", minutes, secs)
    }
}

/** `1.2万` / `3.4亿`，与 Electron 端 `formatCount` 一致。 */
fun formatCount(value: Long): String = when {
    value >= 100_000_000L -> String.format(java.util.Locale.CHINA, "%.1f亿", value / 100_000_000.0)
    value >= 10_000L -> String.format(java.util.Locale.CHINA, "%.1f万", value / 10_000.0)
    else -> value.toString()
}
