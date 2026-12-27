package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.BiliSession
import com.hanversion.bilimusic.android.core.PersistentCookieJar
import com.hanversion.bilimusic.android.model.AudioQuality
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.ui.viewmodel.LyricsController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LyricsServiceTest {
    private val row = """{"id":123,"name":"晴天","singer":["甲","乙"],"duration":"269"}"""
    private val track = Track(id = "BV1", title = "晴天", artist = "甲", cid = "51", duration = 269.0)
    private val timed = """{"code":1,"data":{"content":"[00:03]第一句\n[00:06]第二句"}}"""
    private val options = """{"code":0,"data":{"subtitle":{"subtitles":[
        {"lan":"zh-Hans","lan_doc":"中文","subtitle_url":"//i.example.test/zh"},
        {"lan":"en","lan_doc":"英文","subtitle_url":"//i.example.test/en"}]}}}"""

    private fun client(reply: (HttpUrl) -> String): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val body = when (url.encodedPath) {
                "/" -> ""
                "/x/web-interface/nav" -> """{"data":{"wbi_img":{
                    "img_url":"https://i.example.test/0123456789abcdef0123456789abcdef.png",
                    "sub_url":"https://i.example.test/0123456789abcdef0123456789abcdef.png"}}}"""
                else -> reply(url)
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()

    private fun service(client: OkHttpClient) =
        LyricsService(BiliApi(BiliSession(PersistentCookieJar(), client)), client)

    private fun service(reply: (HttpUrl) -> String) = service(client(reply))

    @Test fun switchingPartsCancelsTheOldSubtitleRequestAndClearsItsMatches() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val client = client { url ->
            when (url.encodedPath) {
                "/x/player/wbi/v2" -> {
                    if (url.queryParameter("cid") == "51") {
                        started.complete(Unit)
                        release.await(8, TimeUnit.SECONDS)
                    }
                    options
                }
                "/zh" -> """{"body":[{"from":0,"content":"第二首"}]}"""
                else -> """{"data":{"items":[$row]}}"""
            }
        }
        val lyrics = LyricsController(this, service(client))
        try {
            lyrics.show(track)
            lyrics.search(track.title)
            withTimeout(4000) {
                started.await()
                lyrics.state.first { it.candidates.isNotEmpty() }
            }
            val pending = client.dispatcher.runningCalls().single { it.request().url.queryParameter("cid") == "51" }
            val next = track.copy(cid = "52", title = "第二首")
            lyrics.show(next)
            val state = withTimeout(4000) { lyrics.state.first { it.result != null } }
            assertTrue(pending.isCanceled())
            assertEquals(next.playbackKey, state.key)
            assertEquals("第二首", state.result?.lines?.first()?.text)
            assertTrue(state.candidates.isEmpty())
            assertNull(state.searchedFor)
        } finally {
            release.countDown()
        }
    }

    @Test fun manualChoiceWinsOverPendingAutomaticMatch() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val client = client { url ->
            when (url.queryParameter("id")) {
                "123" -> {
                    started.complete(Unit)
                    release.await(8, TimeUnit.SECONDS)
                    timed
                }
                "99" -> """{"data":{"content":"手动选择"}}"""
                else -> """{"data":{"items":[$row]}}"""
            }
        }
        val service = service(client)
        val lyrics = LyricsController(this, service)
        val song = track.copy(id = "local")
        try {
            lyrics.show(song)
            withTimeout(4000) { started.await() }
            val pending = client.dispatcher.runningCalls().single { it.request().url.queryParameter("id") == "123" }
            lyrics.choose(LyricCandidate("99", "手动", "乙", "", 0.0, ""))
            val state = withTimeout(4000) { lyrics.state.first { it.result != null } }
            assertTrue(pending.isCanceled())
            assertEquals("oiapi:99", state.result?.sourceId)
            assertEquals("手动", lyrics.initialQuery(song))
            assertEquals("晴天", lyrics.initialQuery(track))
            assertEquals("oiapi:99", service.lyric(song)?.sourceId)
        } finally {
            release.countDown()
        }
    }

    @Test fun networkErrorDiffersFromNoMatchAndRetryRecovers() = runBlocking {
        var offline = true
        val lyrics = LyricsController(this, service { url ->
            if (offline) throw IOException("offline")
            if (url.queryParameter("id") == "123") timed else """{"data":{"items":[$row]}}"""
        })
        lyrics.show(track.copy(id = "local"))
        lyrics.search("晴天")
        val failed = withTimeout(4000) { lyrics.state.first { it.error != null && it.searchError != null } }
        assertFalse(failed.loading || failed.searching)
        offline = false
        lyrics.retry()
        lyrics.search("晴天")
        val recovered = withTimeout(4000) { lyrics.state.first { it.result != null && it.candidates.isNotEmpty() } }
        assertNull(recovered.error)
        assertNull(recovered.searchError)
    }

    @Test fun audioTitleAndLyricsUseTheSamePartWhenIdentifiersAreIncomplete() = runBlocking {
        val client = client { url ->
            when (url.encodedPath) {
                "/x/web-interface/view" -> """{"code":0,"data":{"bvid":"BV1","aid":45,"cid":51,
                    "title":"专辑","duration":500,"pages":[{"page":1,"cid":51,"part":"第一首","duration":231},
                    {"page":2,"cid":52,"part":"第二首","duration":269}]}}"""
                "/x/player/playurl" -> {
                    assertEquals("52", url.queryParameter("cid"))
                    """{"code":0,"data":{"dash":{"audio":[{"id":1,"baseUrl":"https://i.example.test/audio"}]}}}"""
                }
                "/x/player/wbi/v2" -> {
                    assertEquals("52", url.queryParameter("cid"))
                    options
                }
                "/zh" -> """{"body":[{"from":0,"content":"第二首歌词"}]}"""
                else -> throw AssertionError(url.encodedPath)
            }
        }
        val api = BiliApi(BiliSession(PersistentCookieJar(), client))
        val lyrics = LyricsService(api, client)
        val byPage = track.copy(cid = null, videoUrl = "https://www.bilibili.com/video/BV1?foo=1&p=2")
        val byId = track.copy(id = "BV1-p2", cid = null)
        assertEquals(byPage.videoPageUrl, byId.videoPageUrl)
        assertEquals("https://www.bilibili.com/video/BV1/?p=2", byId.videoPageUrl)
        for (part in listOf(byPage, byId, track.copy(cid = "52"))) {
            val audio = api.extractAudio(part, AudioQuality.HIGH)
            assertEquals(52L, audio.cid)
            assertEquals(269.0, audio.duration, 0.0)
            assertEquals("第二首", audio.title)
            assertEquals("第二首歌词", lyrics.lyric(part)?.lines?.single()?.text)
        }
        assertNull(api.detail("BV1").cidForPage(3))
    }

    @Test fun sharedCatalogHasUniqueKeysAndRenderableGradients() {
        assertTrue(musicCategories.isNotEmpty())
        assertEquals(musicCategories.size, musicCategories.distinctBy { it.label }.size)
        musicCategories.forEach { category ->
            assertTrue(category.label.isNotBlank() && category.keyword.isNotBlank())
            assertTrue(category.palette.size >= 2)
            assertTrue(category.palette.all { it.length == 6 && it.toIntOrNull(16) != null })
        }
    }

    @Test fun bothSearchShapesYieldTheSameUniqueCandidates() {
        val old = LyricsProtocol.candidates(Json.parseToJsonElement("""{"data":[$row]}""").jsonObject)
        val current = LyricsProtocol.candidates(
            Json.parseToJsonElement("""{"data":{"items":[$row, {}, $row]}}""").jsonObject,
        )
        assertEquals(1, current.size)
        assertEquals("123", current.single().id)
        assertEquals("甲 / 乙", current.single().artistName)
        assertEquals(269.0, current.single().duration, 0.0)
        assertEquals(old, current)
    }

    @Test fun correctsOnlyMalformedAlbumArtLinks() {
        val base = "https://y.gtimg.cn/music/photo_new/T002R800x800M000test"
        val expected = "$base.jpg?max_age=123"
        for (image in listOf(expected, base + "jpg?max_age=123")) {
            val payload = """{"data":{"items":[{"id":13,"name":"曲目","image":"$image"}]}}"""
            assertEquals(expected, LyricsProtocol.candidates(Json.parseToJsonElement(payload).jsonObject).single().image)
        }
    }

    @Test fun automaticFallbackRetriesMissAndRemembersManualSelection() = runBlocking {
        var searches = 0
        val lyrics = service { url ->
            when {
                url.encodedPath == "/x/player/wbi/v2" -> """{"code":0,"data":{}}"""
                url.queryParameter("id") == "123" -> timed
                url.queryParameter("id") == "99" -> """{"data":{"lyric":"手动匹配"}}"""
                url.queryParameter("keyword") == track.title -> {
                    if (++searches == 1) """{"code":-1}""" else """{"data":{"items":[$row]}}"""
                }
                else -> throw AssertionError(url.encodedPath)
            }
        }
        assertNull(lyrics.lyric(track))
        val result = requireNotNull(lyrics.lyric(track))
        assertEquals(2, searches)
        assertEquals(0, result.activeLineAt(3500))
        assertEquals("oiapi:123", result.sourceId)
        val manual = LyricCandidate("99", "手动", "乙", "", 0.0, "")
        assertFalse(requireNotNull(lyrics.chooseCandidate(manual, track)).synced)
        assertEquals("oiapi:99", lyrics.lyric(track.copy(title = "补齐标题"))?.sourceId)
        lyrics.clearCache(track)
        assertEquals("oiapi:123", lyrics.lyric(track)?.sourceId)
    }

    @Test fun selectedPageOnlyUsesItsOwnSubtitlesAndIgnoresMusicPlaceholders() = runBlocking {
        val seen = mutableListOf<String?>()
        val lyrics = service { url ->
            when (url.encodedPath) {
                "/x/web-interface/view" -> """{"code":0,"data":{"cid":51,"pages":[
                    {"page":1,"cid":51},{"page":2,"cid":52}]}}"""
                "/x/player/wbi/v2" -> {
                    seen += url.queryParameter("cid")
                    options
                }
                "/zh" -> """{"body":[{"from":1,"content":"[音乐]"}]}"""
                "/en" -> """{"body":[{"from":4,"content":"后一句"},{"from":0,"content":"第一句"}]}"""
                else -> throw AssertionError(url.encodedPath)
            }
        }
        val page = track.copy(cid = null, videoUrl = "https://www.bilibili.com/video/BV1?foo=1&p=2")
        val result = requireNotNull(lyrics.lyric(page))
        assertEquals(listOf("52"), seen)
        assertEquals("第一句", result.lines.first().text)
        assertTrue(result.sourceId.startsWith("bili-subtitle-v2:BV1:52:"))
        val choices = lyrics.officialSubtitleOptions(page)
        assertEquals(listOf("中文", "英文"), choices.map { it.label })
        assertEquals("[音乐]", lyrics.chooseOfficialSubtitle(choices.first().id, page)?.lines?.first()?.text)
        assertEquals(1, seen.size)
        assertNotEquals(page.playbackKey, page.copy(cid = "51").playbackKey)
    }

    @Test fun cleaningAndTimestampRulesHandleTitlesTranslationsAndPlainText() {
        assertEquals("晴天", LyricsProtocol.queries("【高音质】《晴天》官方MV").first())
        assertEquals("晴天", LyricsProtocol.cleanTitle("P2. 晴天 【Live】"))
        val candidate = LyricCandidate("id", "测试", "", "", 0.0, "")
        val result = requireNotNull(LrcParser.result(
            "[ar:甲]\r\n[00:03.52]原文\n[00:03.520]译文\n[00:07]下一句\n[120:10.1]最后", candidate,
        ))
        assertEquals("原文\n译文", result.lines.first().text)
        assertEquals(-1, result.activeLineAt(3519))
        assertEquals(0, result.activeLineAt(3520))
        assertEquals(1, result.activeLineAt(7000))
        assertEquals(2, result.activeLineAt(7_210_100))
        val plain = requireNotNull(LrcParser.result("[ti:标题]\n第一行\n第二行", candidate))
        assertFalse(plain.synced)
        assertEquals(2, plain.lines.size)
        assertEquals(-1, plain.activeLineAt(1000))
        assertTrue(requireNotNull(LrcParser.result("[00:02]纯音乐，请欣赏", candidate)).instrumental)
        assertNull(LrcParser.result("[ti:标题]\n[00:00]♪", candidate))
        assertNull(LyricsProtocol.content(Json.parseToJsonElement("""{"code":-1,"data":"失败"}""").jsonObject))
    }
}
