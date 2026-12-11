package com.hanversion.bilimusic.android.core

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonHelpersTest {

    @Test
    fun parseDurationAcceptsTimecodeAndSeconds() {
        assertEquals(754.0, parseDuration(JsonPrimitive("12:34")), 0.0)
        assertEquals(3753.0, parseDuration(JsonPrimitive("1:02:33")), 0.0)
        assertEquals(90.0, parseDuration(JsonPrimitive(90)), 0.0)
        assertEquals(90.5, parseDuration(JsonPrimitive("90.5")), 0.0)
    }

    @Test
    fun parseCountTextHandlesChineseUnits() {
        assertEquals(123_000L, parseCountText("12.3万"))
        assertEquals(340_000_000L, parseCountText("3.4亿"))
        assertEquals(456L, parseCountText("456"))
    }

    @Test
    fun stripHtmlRemovesTagsAndEntities() {
        assertEquals("abc & \"d\"", stripHtml("<em>abc</em> &amp; &quot;d&quot;"))
    }

    @Test
    fun normalizeImageUrlForcesHttps() {
        assertEquals("https://i0.hdslb.com/a.png", normalizeBiliImageUrl("http://i0.hdslb.com/a.png"))
        assertEquals("https://i0.hdslb.com/a.png", normalizeBiliImageUrl("//i0.hdslb.com/a.png"))
        assertEquals("https://i0.hdslb.com/a.png", normalizeBiliImageUrl("https://i0.hdslb.com/a.png"))
        assertEquals("", normalizeBiliImageUrl(""))
    }

    @Test
    fun formatTimecodeMatchesDesktopStyle() {
        assertEquals("--:--", formatTimecode(0.0))
        assertEquals("3:07", formatTimecode(187.4))
        assertEquals("1:02:33", formatTimecode(3753.0))
    }

    @Test
    fun formatCountMatchesDesktopStyle() {
        assertEquals("999", formatCount(999))
        assertEquals("1.2万", formatCount(12_345))
        assertEquals("3.4亿", formatCount(340_000_000))
    }

    @Test
    fun lenientAccessorsTolerateMissingAndNullValues() {
        assertEquals(0L, (null as kotlinx.serialization.json.JsonElement?).long())
        assertEquals("", kotlinx.serialization.json.JsonNull.string())
        assertFalse(kotlinx.serialization.json.JsonNull.bool())
        assertTrue(JsonPrimitive(true).bool())
        assertEquals("123", JsonPrimitive(123).string())
        assertTrue(kotlinx.serialization.json.JsonNull.asArray().isEmpty())
    }
}
