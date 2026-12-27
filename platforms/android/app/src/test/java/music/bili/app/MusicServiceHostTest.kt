package music.bili.app

import android.content.Intent
import android.os.Looper
import music.bili.core.Command
import music.bili.core.Phase
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** The production media service drives the core. Robolectric supplies the OS
 * and audio sink. These tests do not provide evidence of hardware output. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicServiceHostTest {
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        do {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error(message)
    }

    @Test fun media3PreparesPlaysAndPauses() {
        val root = Files.createTempDirectory("bm-player").toFile()
        check(File(requireNotNull(System.getProperty("scenario.dir"))).copyRecursively(root))
        MusicClient.testDirectory = root
        try {
            val service = Robolectric.buildService(MusicService::class.java).create()
            val local = service.get().onBind(Intent(UI_BIND)) as MusicService.Local
            try {
                await("player not restored") { local.binding.opened?.getOrThrow()?.player?.current != null }
                val client = local.client
                check(client.send(Command.Resume) > 0)
                await("no playback event from Media3") { client.player?.phase == Phase.PLAYING }
                check(client.resolution == null)
                val id = client.player!!.instance
                check(client.send(Command.Pause) > 0)
                await("missing pause") { client.player?.phase == Phase.PAUSED }
                check(client.player!!.instance == id)
            } finally {
                service.destroy()
                await("reader did not exit") { local.binding.termination.isDone }
                local.binding.termination.get()
            }
        } finally {
            MusicClient.testDirectory = null
            root.deleteRecursively()
        }
    }
}
