package music.bili.app

import android.content.*
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import music.bili.core.Command
import music.bili.core.Track
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Explicit hardware-only experiment. Use an anonymous, empty installation.
 * No identifiers, cookies, request parameters or media URLs enter the result. */
@OptIn(UnstableApi::class)
class OnlineStartup {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext

    private class Sample(private val client: MusicClient) : AnalyticsListener {
        private var instance: Long? = null
        private var buffering: Long? = null
        private var ready: Long? = null
        private var playing: Long? = null
        private var decoderReady: Long? = null
        private var decoderInit: Long? = null
        private var advancing: Long? = null
        val finished = CompletableDeferred<Unit>()

        private fun accepts(event: EventTime): Boolean {
            val timeline = event.timeline
            if (event.windowIndex !in 0 until timeline.windowCount) return false
            val item = timeline.getWindow(event.windowIndex, Timeline.Window()).mediaItem
            val id = item.mediaId.toLongOrNull() ?: return false
            if (id != client.player?.instance) return false
            if (instance == null) instance = id
            if (instance != id) {
                finished.completeExceptionally(IllegalStateException("Source changed during startup"))
                return false
            }
            return true
        }

        private fun complete() {
            if (buffering != null && ready != null && playing != null &&
                decoderReady != null && advancing != null) finished.complete(Unit)
        }

        override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
            if (!accepts(eventTime)) return
            when (state) {
                Player.STATE_BUFFERING -> if (buffering == null) buffering = eventTime.realtimeMs
                Player.STATE_READY -> if (ready == null) ready = eventTime.realtimeMs
            }
            complete()
        }

        override fun onIsPlayingChanged(eventTime: EventTime, isPlaying: Boolean) {
            if (isPlaying && accepts(eventTime) && playing == null) {
                playing = eventTime.realtimeMs
                complete()
            }
        }

        override fun onAudioDecoderInitialized(eventTime: EventTime, decoderName: String,
            initializedTimestampMs: Long, initializationDurationMs: Long) {
            if (accepts(eventTime) && decoderReady == null) {
                decoderReady = initializedTimestampMs
                decoderInit = initializationDurationMs
                complete()
            }
        }

        override fun onAudioPositionAdvancing(eventTime: EventTime, playoutStartSystemTimeMs: Long) {
            if (accepts(eventTime) && advancing == null) {
                advancing = eventTime.realtimeMs
                complete()
            }
        }

        fun report(begin: Long): JSONObject {
            val resolution = requireNotNull(client.resolution)
            check(resolution.online && instance == client.player?.instance)
            val detailUs = requireNotNull(resolution.detailUs)
            val resolved = client.resolvedAtNanos / 1_000_000
            val firstBuffer = requireNotNull(buffering)
            val prepared = requireNotNull(ready)
            val decoded = requireNotNull(decoderReady)
            val output = requireNotNull(advancing)
            check(begin <= resolved && resolved <= firstBuffer && firstBuffer <= prepared)
            check(decoded in resolved..output && output > begin)
            return JSONObject().put("ok", true).put("profile", "physical device, anonymous online")
                .put("sdk", Build.VERSION.SDK_INT).put("model", Build.MODEL)
                .put("online", true)
                .put("detailRequestMs", detailUs / 1000.0)
                .put("playUrlRequestMs", resolution.playUrlUs / 1000.0)
                .put("sourceSelectionMs", resolution.selectionUs / 1000.0)
                .put("sourceResolvedAtMs", resolved - begin)
                .put("bufferingAtMs", firstBuffer - begin)
                .put("initialBufferMs", prepared - firstBuffer)
                .put("decoderInitializationMs", requireNotNull(decoderInit))
                .put("decoderReadyAtMs", decoded - begin)
                .put("playerReadyAtMs", prepared - begin)
                .put("playingAtMs", requireNotNull(playing) - begin)
                .put("networkStartupMs", output - begin)
        }
    }

    @Test fun onlinePlayback() {
        check(BuildConfig.DEBUG)
        val bvid = requireNotNull(InstrumentationRegistry.getArguments().getString("benchmarkBvid"))
        require(Regex("BV[0-9A-Za-z]{10}").matches(bvid))
        val directory = File(app.cacheDir, "online-" + UUID.randomUUID())
        val connected = CompletableFuture<MusicService.Local>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete(binder as MusicService.Local)
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        var bound = false
        var activity: ActivityScenario<MainActivity>? = null
        try {
            check(directory.mkdir())
            File(directory, "legacy.json").writeText(
                """{"bilimusic_settings":{"showLyrics":false,"autoSync":false}}""")
            MusicClient.testDirectory = directory
            activity = ActivityScenario.launch(MainActivity::class.java)
            bound = app.bindService(Intent(app, MusicService::class.java).setAction(UI_BIND),
                connection, Context.BIND_AUTO_CREATE)
            check(bound)
            val service = connected.get(15, TimeUnit.SECONDS)
            val report = runBlocking {
                withContext(Dispatchers.Main) {
                    val client = withTimeout(15_000) {
                        snapshotFlow { service.binding.opened }.filterNotNull().first().getOrThrow()
                    }
                    withTimeout(15_000) { snapshotFlow { client.player }.filterNotNull().first() }
                    check(client.player?.current == null && client.downloads.isEmpty())
                    val sample = Sample(client)
                    val track = Track(bvid, "在线起播测试", "", null, "", 0.0, "", bvid,
                        null, null, 0L, false, null)
                    service.observeDecoder(sample)
                    try {
                        val begin = SystemClock.elapsedRealtime()
                        check(client.send(Command.Play(track)) > 0)
                        withTimeout(90_000) { sample.finished.await() }
                        sample.report(begin)
                    } finally {
                        service.stopObservingDecoder(sample)
                        client.send(Command.Pause)
                    }
                }
            }
            instrumentation.sendStatus(2, Bundle().apply { putString("BILIMUSIC_PERF", report.toString()) })
        } finally {
            if (bound) app.unbindService(connection)
            activity?.close()
            app.stopService(Intent(app, MusicService::class.java))
            if (connected.isDone) connected.get().binding.termination.get(30, TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            MusicClient.testDirectory = null
            directory.deleteRecursively()
        }
    }
}
