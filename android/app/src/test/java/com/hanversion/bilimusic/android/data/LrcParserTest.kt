package com.hanversion.bilimusic.android.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcParserTest {

    @Test
    fun parsesSingleAndMultipleTimeTags() {
        val lrc = "[ti:测试]\n[00:01.50]第一句\n[00:02.00][00:03.00]重复句\n[00:04]尾\n"
        val lines = LrcParser.parse(lrc)
        assertEquals(4, lines.size)
        assertEquals(1.5, lines[0].time, 0.0001)
        assertEquals("第一句", lines[0].text)
        assertEquals(listOf(2.0, 3.0), lines.subList(1, 3).map { it.time })
        assertEquals("重复句", lines[1].text)
        assertEquals(4.0, lines[3].time, 0.0001)
    }

    @Test
    fun skipsMetaLinesAndBlankText() {
        val lines = LrcParser.parse("[ar:歌手]\n[00:01.00]\n[00:02.00]   \n[00:03.00]正文\n")
        assertEquals(1, lines.size)
        assertEquals("正文", lines.first().text)
    }

    @Test
    fun sortsByTime() {
        val lines = LrcParser.parse("[00:05.00]后\n[00:01.00]前\n")
        assertEquals(listOf("前", "后"), lines.map { it.text })
    }

    @Test
    fun padsMillisecondFractions() {
        val lines = LrcParser.parse("[00:01.5]半秒\n[00:02.05]五十毫秒\n")
        assertEquals(1.5, lines[0].time, 0.0001)
        assertEquals(2.05, lines[1].time, 0.0001)
    }
}
