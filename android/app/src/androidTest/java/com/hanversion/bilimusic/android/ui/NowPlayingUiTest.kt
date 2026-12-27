package com.hanversion.bilimusic.android.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.hanversion.bilimusic.android.data.LyricLine
import com.hanversion.bilimusic.android.data.LyricResult
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerState
import com.hanversion.bilimusic.android.ui.components.LyricsPanel
import com.hanversion.bilimusic.android.ui.components.PlayerTransport
import com.hanversion.bilimusic.android.ui.components.TrackRow
import com.hanversion.bilimusic.android.ui.screens.PlayerHeader
import com.hanversion.bilimusic.android.ui.screens.PlayerLayout
import com.hanversion.bilimusic.android.ui.theme.BiliMusicTheme
import com.hanversion.bilimusic.android.ui.viewmodel.LyricsUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NowPlayingUiTest {
    @get:Rule val compose = createComposeRule()

    private val song = Track(
        id = "BVdemo",
        title = "特别长的曲目标题，用于检查多行显示以及控制按钮在小屏幕上的位置",
        artist = "音乐人",
        bvid = "BVdemo",
    )
    private val lines = List(32) {
        LyricLine(it * 2.0, if (it == 8) "很长的一句需要换行\nTranslation of line eight" else "第 ${it + 1} 行")
    }
    private val synced = LyricResult(lines, true, false, "示例", song.artist, "fixture")

    private fun assertCentered(index: Int) {
        compose.waitForIdle()
        val viewport = compose.onNodeWithTag("lyrics").fetchSemanticsNode().boundsInRoot
        val current = compose.onNodeWithText(lines[index].text).assertIsSelected().fetchSemanticsNode().boundsInRoot
        assertEquals("line $index", viewport.center.y, current.center.y, 4f)
    }

    @Test fun firstWrappedAndLastLinesCenterAndClickSeeks() {
        var time by mutableLongStateOf(0L)
        compose.setContent {
            LyricsPanel(
                LyricsUiState(result = synced), time, { time = it }, {}, {},
                Modifier.size(300.dp, 340.dp).testTag("lyrics"),
            )
        }
        assertCentered(0)
        compose.onNodeWithText(lines[1].text).performClick()
        compose.runOnIdle { assertEquals(2000L, time) }
        assertCentered(1)
        compose.runOnIdle { time = 16000 }
        assertCentered(8)
        compose.runOnIdle { time = lines.last().positionMs }
        assertCentered(lines.lastIndex)
    }

    @Test fun manuallyBrowsingPausesFollowingAndCanReturn() {
        var time by mutableLongStateOf(16000)
        compose.setContent {
            LyricsPanel(
                LyricsUiState(result = synced), time, { time = it }, {}, {},
                Modifier.size(300.dp, 340.dp).testTag("lyrics"),
            )
        }
        assertCentered(8)
        compose.onNodeWithTag("lyrics").performTouchInput { swipeUp(durationMillis = 700) }
        compose.runOnIdle { time = 18000 }
        compose.onNodeWithText("回到当前行").assertIsDisplayed().performClick()
        assertCentered(9)
        compose.onNodeWithTag("lyrics").performTouchInput { swipeUp(durationMillis = 700) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(4000)
        assertCentered(9)
    }

    @Test fun plainLyricsCannotSeekAndEmptyStateOffersRetryAndMatching() {
        var ui by mutableStateOf(LyricsUiState(result = synced.copy(synced = false)))
        var retries = 0
        var matches = 0
        compose.setContent {
            LyricsPanel(ui, 2000, { error("plain lyrics must not seek") }, { matches++ }, { retries++ }, Modifier.fillMaxSize())
        }
        compose.onNodeWithText("该版本没有逐行时间轴").assertIsDisplayed()
        compose.onNodeWithText(lines.first().text).assertHasNoClickAction()
        compose.runOnIdle { ui = LyricsUiState() }
        compose.onNodeWithText("手动搜索歌词").performClick()
        compose.onNodeWithText("重试").performClick()
        compose.runOnIdle {
            assertEquals(1, matches)
            assertEquals(1, retries)
        }
    }

    @Test fun progressVolumeAndTrackIndicatorReflectThePlayer() {
        var state by mutableStateOf(PlayerState(currentTrack = song, progressMs = 60_000, durationMs = 240_000))
        var seeks = 0
        compose.setContent {
            BiliMusicTheme {
                Column {
                    TrackRow(song, onClick = {}, playback = state.trackPlayback, index = 1)
                    PlayerTransport(
                        state, isFavorite = false, downloading = false, compact = false,
                        onPlay = { state = state.copy(isPlaying = !state.isPlaying) },
                        onPrevious = {}, onNext = {}, onShuffle = {}, onRepeat = {},
                        onSeek = {
                            seeks++
                            state = state.copy(progressMs = it)
                        },
                        onVolume = { state = state.copy(volume = it) },
                        onLike = {}, onDownload = {}, onOpenVideo = {},
                    )
                }
            }
        }
        compose.onNodeWithText("1:00").assertIsDisplayed()
        compose.onNodeWithText("-3:00").assertIsDisplayed()
        compose.onNodeWithContentDescription("播放进度").performSemanticsAction(SemanticsActions.SetProgress) { it(0.75f) }
        compose.onNodeWithText("3:00").assertIsDisplayed()
        compose.onNodeWithText("-1:00").assertIsDisplayed()
        compose.onNodeWithContentDescription("应用音量").performSemanticsAction(SemanticsActions.SetProgress) { it(0.35f) }
        compose.onNodeWithText("应用音量 35%").assertIsDisplayed()
        compose.onNodeWithContentDescription("正在播放").assertDoesNotExist()
        compose.onNodeWithContentDescription("播放").performClick()
        compose.onNodeWithContentDescription("正在播放").assertIsDisplayed()
        compose.onNodeWithContentDescription("暂停").performClick()
        compose.onNodeWithContentDescription("正在播放").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, seeks)
            assertEquals(180_000L, state.progressMs)
        }
    }

    @Test fun portraitLandscapeAndTabletKeepLyricsAndTransportReachable() {
        var size by mutableStateOf(320 to 480)
        var showing by mutableStateOf(true)
        var scale by mutableStateOf(1f)
        compose.setContent {
            BiliMusicTheme {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val density = minOf(constraints.maxWidth.toFloat() / size.first, constraints.maxHeight.toFloat() / size.second)
                    CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                        Column(Modifier.size(size.first.dp, size.second.dp)) {
                            PlayerHeader(showing, {}, { showing = !showing }, {}, {}, {}, {})
                            PlayerLayout(
                                song, showing, { showing = true },
                                lyrics = { wide ->
                                    LyricsPanel(
                                        LyricsUiState(result = synced), 16000, {}, {}, {},
                                        Modifier.fillMaxSize().testTag("lyrics"), showSource = wide,
                                    )
                                },
                                transport = { compact ->
                                    PlayerTransport(
                                        PlayerState(currentTrack = song), false, false, compact,
                                        onPlay = {}, onPrevious = {}, onNext = {}, onShuffle = {}, onRepeat = {},
                                        onSeek = {}, onVolume = {}, onLike = {}, onDownload = {}, onOpenVideo = {},
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
        for ((width, height, font) in listOf(
            Triple(320, 480, 1f), Triple(360, 650, 1.5f),
            Triple(660, 308, 1f), Triple(1024, 720, 1f),
        )) {
            compose.runOnIdle { size = width to height; scale = font }
            compose.onNodeWithTag("lyrics").assertIsDisplayed()
            compose.onNodeWithText(lines[8].text).assertIsDisplayed().assertIsSelected()
            compose.onNodeWithContentDescription("播放进度").assertIsNotEnabled()
            for (label in listOf("播放", "上一首", "下一首", "喜欢", "歌词匹配", "播放队列", "打开原视频")) {
                compose.onNodeWithContentDescription(label).assertIsDisplayed().assertHasClickAction()
            }
            compose.onNodeWithContentDescription("切换歌词").performClick()
            compose.onNodeWithTag("lyrics").assertDoesNotExist()
            compose.onNodeWithContentDescription("播放").assertIsDisplayed()
            compose.onNodeWithContentDescription("切换歌词").performClick()
        }
    }
}
