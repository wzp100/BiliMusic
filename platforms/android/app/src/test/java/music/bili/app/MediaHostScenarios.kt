package music.bili.app

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Rule
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Drive the production Activity, playback service, Media3 renderer and Rust
 * actor. Robolectric supplies the application lifecycle, binder routing and
 * audio sink. The native suite separately exercises real system controls.
 */
abstract class MediaHostScenarios {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private var service: ServiceController<MusicService>? = null
    private var activity: ActivityController<MainActivity>? = null
    private lateinit var local: MusicService.Local
    private lateinit var driver: ScenarioDriver

    private fun pump() {
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
        ui.mainClock.advanceTimeBy(32L)
    }

    private fun open() {
        val controller = Robolectric.buildService(MusicService::class.java).create()
        service = controller
        val intent = Intent(app, MusicService::class.java).setAction(UI_BIND)
        local = controller.get().onBind(intent) as MusicService.Local
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(
            intent, ComponentName(app, MusicService::class.java), local)
        activity = Robolectric.buildActivity(MainActivity::class.java).setup()
    }

    private fun close() {
        activity?.pause()?.stop()?.destroy()
        activity = null
        service?.let {
            it.destroy()
            ui.waitUntil(20_000) {
                shadowOf(Looper.getMainLooper()).idle()
                local.binding.termination.isDone
            }
            local.binding.termination.get()
        }
        service = null
    }

    private fun operate(id: String) {
        when (id) {
            "playback.restore" -> { close(); open() }
            "playback.system" -> {
                val future = MediaController.Builder(app, local.sessionToken).buildAsync()
                ui.waitUntil(20_000) { pump(); future.isDone }
                val remote = future.get()
                try {
                    check(remote.isConnected)
                    remote.pause()
                    ui.waitUntil(20_000) { pump(); local.client.player?.wantsPlay == false }
                } finally {
                    remote.release()
                }
            }
            "playback.background" -> {
                val controller = requireNotNull(activity)
                val before = driver.seconds()
                controller.pause().stop()
                check(controller.get().lifecycle.currentState == Lifecycle.State.CREATED)
                ui.waitUntil(20_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
                    local.decoderPositionMs() >= (before + 2) * 1000L
                }
                controller.restart().start().resume().visible()
                ui.waitUntil(20_000) { pump(); driver.seconds() >= before + 2 }
            }
            else -> error("Unsupported service action: $id")
        }
    }

    protected fun exercise(id: String) {
        val dir = Files.createTempDirectory("bm-service-ui").toFile()
        try {
            check(File(requireNotNull(System.getProperty("scenario.dir"))).copyRecursively(dir))
            MusicClient.testDirectory = dir
            ui.mainClock.autoAdvance = false
            driver = ScenarioDriver(ui, ::operate, pump = ::pump, timeoutMs = 20_000)
            open()
            val actions = JSONObject(File(requireNotNull(System.getProperty("actions.file"))).readText())
            driver.run(actions, id)
        } finally {
            try { close() } finally {
                MusicClient.testDirectory = null
                dir.deleteRecursively()
            }
        }
    }
}
