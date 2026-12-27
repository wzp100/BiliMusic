package music.bili.app

import android.content.*
import android.os.*
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import music.bili.core.Command
import music.bili.core.LyricsSource
import music.bili.core.Phase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil

/** Opt-in run on a dedicated, unlocked physical phone. No injected player or
 * synthetic clock. The only fixtures are the isolated library and PCM files. */
class DevicePerformance {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext
    private val battery get() = requireNotNull(app.getSystemService(BatteryManager::class.java))
    private fun energy() = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
    private fun elapsed(start: Long) = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
    private fun p95(values: List<Double>) = values.sorted()[ceil(values.size * .95).toInt() - 1]

    @Test fun offlinePlayback() {
        check(BuildConfig.DEBUG)
        val temp = File(app.cacheDir, "perf-" + UUID.randomUUID())
        val meter = HandlerThread("window-frame-meter").apply { start() }
        val handler = Handler(meter.looper)
        val frames = mutableListOf<Double>()
        var dropped = 0
        var refreshHz = 0.0
        val listener = Window.OnFrameMetricsAvailableListener { _, frame, lost ->
            dropped += lost
            if (frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
                val nanos = frame.getMetric(FrameMetrics.TOTAL_DURATION)
                if (nanos > 0) frames.add(nanos / 1_000_000.0)
            }
        }
        val connected = CompletableFuture<MusicService.Local>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete(binder as MusicService.Local)
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        var bound = false
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            for (asset in listOf("offline.test", "legacy.json", "Downloads/track_a.wav")) {
                val dest = File(temp, asset)
                dest.parentFile!!.mkdirs()
                instrumentation.context.assets.open(asset).use { src ->
                    dest.outputStream().use { src.copyTo(it) }
                }
            }
            MusicClient.testDirectory = temp
            val launch = SystemClock.elapsedRealtimeNanos()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            ui.waitUntil(30_000) {
                ui.onAllNodesWithTag("playback.expanded", useUnmergedTree = true)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            val startup = elapsed(launch)
            scenario.onActivity { activity ->
                refreshHz = activity.window.decorView.display.refreshRate.toDouble()
                activity.window.addOnFrameMetricsAvailableListener(listener, handler)
            }
            bound = app.bindService(Intent(app, MusicService::class.java).setAction(UI_BIND),
                connection, Context.BIND_AUTO_CREATE)
            check(bound)
            val service = connected.get(10, TimeUnit.SECONDS)
            val client = service.client
            val response = mutableListOf<Double>()
            val audio = mutableListOf<Double>()
            val pss = mutableListOf<Int>()
            val lines = mutableListOf<Double>()
            val begin = SystemClock.elapsedRealtimeNanos()
            val charging = battery.isCharging
            val startCharge = energy()
            ui.onNodeWithTag("playback.expanded", useUnmergedTree = true).performClick()
            runBlocking {
                repeat(36) { index ->
                    withTimeout(10_000) {
                        withContext(Dispatchers.Main) {
                            val old = requireNotNull(client.player).instance
                            val start = SystemClock.elapsedRealtimeNanos()
                            check(client.send(Command.Next) != 0L)
                            val next = snapshotFlow { client.player }.filterNotNull().first { it.instance != old }
                            response.add(elapsed(start))
                            snapshotFlow { client.player }.filterNotNull().first {
                                it.instance == next.instance && it.phase == Phase.PLAYING
                            }
                            audio.add(elapsed(start))
                        }
                    }
                    if (index % 4 == 3) pss.add(Debug.getPss().toInt())
                }
                withTimeout(30_000) {
                    withContext(Dispatchers.Main) {
                        client.send(Command.Pause)
                        snapshotFlow { client.player?.phase }.first { it == Phase.PAUSED }
                        val lrc = (0..40).joinToString("\n") {
                            val centiseconds = it * 40
                            String.format(Locale.ROOT, "[00:%02d.%02d]第 %d 句",
                                centiseconds / 100, centiseconds % 100, it)
                        }
                        client.send(Command.Seek(0))
                        client.send(Command.ImportLyrics(lrc))
                        snapshotFlow { client.lyrics }.first { it?.source == LyricsSource.IMPORTED }
                    }
                }
            }
            ui.onNodeWithTag("lyrics.display", useUnmergedTree = true).performClick()
            runBlocking {
                withTimeout(35_000) {
                    withContext(Dispatchers.Main) {
                        client.send(Command.Resume)
                        snapshotFlow { client.line }.filterNotNull().filter { it in 1..40 }.first { line ->
                            lines.add(abs(service.decoderPositionMs() - line * 400L).toDouble())
                            line == 40
                        }
                        client.send(Command.Pause)
                    }
                }
            }
            val duration = elapsed(begin)
            val endCharge = energy()
            val power = if (!charging && !battery.isCharging && endCharge > 0 && startCharge > endCharge)
                (startCharge - endCharge) * 3.6 / duration else null
            scenario.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
            meter.quitSafely()
            meter.join(5_000)
            check(!meter.isAlive && frames.isNotEmpty() && refreshHz > 0.0)
            val ok = lines.size == 40 && p95(lines) <= 100 && p95(response) <= 100
            val report = JSONObject()
                .put("ok", ok).put("profile", "instrumented debug, localized PCM")
                .put("sdk", Build.VERSION.SDK_INT).put("model", Build.MODEL)
                .put("activityToControlsMs", startup).put("displayHz", refreshHz)
                .put("frameCount", frames.size).put("frameDurationP95Ms", p95(frames))
                .put("overBudgetFrameCount", frames.count { it > 1000.0 / refreshHz })
                .put("lostFrameMetricReports", dropped).put("nextSamplesMs", JSONArray(response))
                .put("nextP95Ms", p95(response)).put("offlineToPlayingP95Ms", p95(audio))
                .put("lyricErrorsMs", JSONArray(lines)).put("lyricP95Ms", p95(lines))
                .put("processPssKiB", JSONArray(pss)).put("durationMs", duration)
                .put("wholeDeviceDischargeMw", power ?: JSONObject.NULL)
                .put("networkStartupMs", JSONObject.NULL)
            instrumentation.sendStatus(2, Bundle().apply { putString("BILIMUSIC_PERF", report.toString()) })
            check(ok) { "Missing lyric lines or local P95 over 100 ms" }
        } finally {
            if (bound) app.unbindService(connection)
            scenario?.close()
            app.stopService(Intent(app, MusicService::class.java))
            if (connected.isDone) connected.get().binding.termination.get(30, TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            MusicClient.testDirectory = null
            temp.deleteRecursively()
            meter.quitSafely()
        }
    }
}
