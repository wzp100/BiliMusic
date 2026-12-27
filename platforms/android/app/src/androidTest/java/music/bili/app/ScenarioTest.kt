package music.bili.app

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.lifecycle.Lifecycle
import java.util.concurrent.CompletableFuture
import androidx.test.espresso.IdlingPolicies
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Rule
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** One disposable installation per case. This runner uses the real
 * MediaSessionService and ExoPlayer, including on background/foreground. */
abstract class ScenarioTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext
    private val assets get() = instrumentation.context.assets
    private var activity: MainActivity? = null
    private lateinit var driver: ScenarioDriver
    private val timeout = InstrumentationRegistry.getArguments().getString("timeoutMs")?.toLong() ?: 30_000L

    private fun launch() {
        // The framework ActivityScenario invoker uses a fixed 45s limit and
        // launches an extra activity during shutdown. Observe the target's
        // own RESUMED callback with the same timeout as other device steps.
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val resumed = CompletableFuture<MainActivity>()
        val observer = ActivityLifecycleCallback { target, stage ->
            if (target is MainActivity && stage == Stage.RESUMED) resumed.complete(target)
        }
        monitor.addLifecycleCallback(observer)
        try {
            app.startActivity(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            activity = resumed.get(timeout, TimeUnit.MILLISECONDS)
        } finally {
            monitor.removeLifecycleCallback(observer)
        }
    }
    private fun state() = ui.runOnUiThread { requireNotNull(activity).lifecycle.currentState }
    private fun close() {
        val termination = ui.runOnUiThread { activity?.connection?.termination }
        activity?.let { current ->
            ui.runOnUiThread { current.finishAndRemoveTask() }
            ui.waitUntil(timeout) { ui.runOnUiThread { current.isDestroyed } }
            activity = null
        }
        app.stopService(Intent(app, MusicService::class.java))
        termination?.get(timeout, TimeUnit.MILLISECONDS)
        instrumentation.waitForIdleSync()
    }
    private fun hideKeyboard() {
        // Text input schedules a focus and keyboard request for the next
        // frame. A hide sent before that request can leave the keyboard over
        // the next control, even when a semantic click reports success.
        ui.mainClock.advanceTimeBy(64L)
        ui.waitForIdle()
        val decor = ui.runOnUiThread {
            val current = requireNotNull(activity)
            val root = current.window.decorView
            WindowCompat.getInsetsController(current.window, root).hide(WindowInsetsCompat.Type.ime())
            root
        }
        ui.mainClock.advanceTimeBy(64L)
        ui.waitForIdle()
        ui.waitUntil(timeout) {
            ui.mainClock.advanceTimeByFrame()
            ui.runOnUiThread {
                ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) != true
            }
        }
    }
    private fun key(code: Int) {
        val result = instrumentation.uiAutomation.executeShellCommand("input keyevent $code")
        ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes() }
    }

    private fun operate(id: String) {
        when (id) {
            "playback.restore" -> { close(); launch() }
            "playback.system" -> key(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
            "playback.background" -> {
                val before = driver.seconds()
                key(android.view.KeyEvent.KEYCODE_HOME)
                val until = SystemClock.elapsedRealtime() + timeout
                while (state().isAtLeast(Lifecycle.State.STARTED)) {
                    check(SystemClock.elapsedRealtime() < until) { "Activity stayed in foreground" }
                    SystemClock.sleep(100)
                }
                SystemClock.sleep(2400)
                app.startActivity(Intent(app, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                ui.waitUntil(timeout) {
                    state() == Lifecycle.State.RESUMED && driver.seconds() >= before + 2
                }
            }
            else -> error("Unsupported platform operation $id")
        }
    }

    protected fun scenario(id: String) {
        check(BuildConfig.DEBUG)
        IdlingPolicies.setMasterPolicyTimeout(timeout, TimeUnit.MILLISECONDS)
        IdlingPolicies.setIdlingResourceTimeout(timeout, TimeUnit.MILLISECONDS)
        val directory = File(app.cacheDir, "test-" + UUID.randomUUID())
        try {
            for (name in listOf("legacy.json", "Downloads/track_a.wav", "offline.test")) {
                val to = File(directory, name)
                to.parentFile!!.mkdirs()
                assets.open(name).use { input -> to.outputStream().use { input.copyTo(it) } }
            }
            MusicClient.testDirectory = directory
            val actions = JSONObject(assets.open("ui.json").bufferedReader().use { it.readText() })
            // The seek bar interpolates between real decoder samples. Waiting
            // for every animation to end makes a continuously playing screen
            // non-idle in Espresso. Only Compose's test clock is controlled.
            // Media3, service callbacks and all deadlines keep real time.
            ui.mainClock.autoAdvance = false
            driver = ScenarioDriver(
                ui, ::operate, pump = { ui.mainClock.advanceTimeBy(32L) },
                afterInput = ::hideKeyboard, timeoutMs = timeout
            )
            launch()
            driver.run(actions, id)
        } finally {
            close()
            MusicClient.testDirectory = null
            directory.deleteRecursively()
        }
    }
}
