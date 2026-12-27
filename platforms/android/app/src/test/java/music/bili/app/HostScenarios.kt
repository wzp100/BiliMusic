package music.bili.app

import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.*
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.nio.file.Files
import music.bili.core.AudioAction
import music.bili.core.AudioOp
import java.util.concurrent.CopyOnWriteArrayList

/** Fast Compose and Rust checks for non-playing scenarios. MediaHostScenarios
 * runs the playback group with a service. Device evidence is always separate. */
abstract class HostScenarios {
    @get:Rule val ui = createComposeRule()
    protected fun exercise(id: String) {
        val directory = Files.createTempDirectory("bm-compose").toFile()
        val fixtures = File(requireNotNull(System.getProperty("scenario.dir")))
        check(fixtures.copyRecursively(directory, overwrite = true))
        MusicClient.testDirectory = directory
        val actionsSent = CopyOnWriteArrayList<AudioAction>()
        val client = ui.runOnUiThread {
            MusicClient(ApplicationProvider.getApplicationContext()) { actionsSent.add(it) }
        }
        try {
            ui.setContent { MusicApp(client) }
            val actions = JSONObject(File(requireNotNull(System.getProperty("actions.file"))).readText())
            ui.mainClock.autoAdvance = false
            ScenarioDriver(ui, { error("A device is required for $it") },
                pump = {
                    shadowOf(Looper.getMainLooper()).idle()
                    ui.mainClock.advanceTimeBy(32L)
                }, timeoutMs = 8_000).run(actions, id)
            ui.runOnUiThread { shadowOf(Looper.getMainLooper()).idle() }
            // Even while paused these controls must notify the native adapter.
            when (id) {
                "playback.queue.clear" -> check(actionsSent.single().op == AudioOp.STOP)
                "playback.volume" -> check(actionsSent.single().let { it.op == AudioOp.VOLUME && it.volume in 0.47..0.53 })
                "playback.mute" -> check(actionsSent.map { it.volume } == listOf(0.0, 0.8))
                else -> check(actionsSent.isEmpty()) { "This scenario requires native playback" }
            }
        } finally {
            ui.runOnUiThread { client.close() }
            MusicClient.testDirectory = null
            directory.deleteRecursively()
        }
    }
}
