package music.bili.app

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import music.bili.core.Command
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ServiceClientTest {
    private val temp = Files.createTempDirectory("bm-service").toFile()
    private val clients = mutableListOf<ServiceClient>()
    private fun open() = ServiceClient(ApplicationProvider.getApplicationContext()) {
        assertEquals(music.bili.core.AudioOp.VOLUME, it.op)
    }.also { clients += it }

    private fun await(description: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(5)
        } while (System.nanoTime() < end)
        fail(description)
    }

    @Before fun prepare() {
        check(File(requireNotNull(System.getProperty("scenario.dir"))).copyRecursively(temp))
        MusicClient.testDirectory = temp
    }
    @After fun clean() {
        for (client in clients) {
            client.close()
            await("storage worker did not stop") { client.termination.isDone }
            client.termination.get()
        }
        MusicClient.testDirectory = null
        temp.deleteRecursively()
    }

    @Test fun rebindWaitsForQueuedCommandsToBeFlushed() {
        val first = open()
        first.send(Command.SetVolume(0.31))
        await("queued volume was never applied") { first.opened?.getOrThrow()?.player?.volume == 0.31 }
        first.close()
        first.send(Command.SetVolume(0.76))
        val second = open()
        await("missing restored volume") { second.opened?.getOrThrow()?.player != null }
        assertTrue(first.termination.isDone)
        assertNull(first.opened)
        assertEquals(0.31, requireNotNull(second.opened).getOrThrow().player!!.volume, 0.001)
    }

    @Test fun shutdownBeforeOpeningDoesNotReattachTheClient() {
        val first = open()
        first.close()
        first.close()
        val another = open()
        await("replacement did not open") { another.opened?.getOrThrow()?.library != null }
        assertNull(first.opened)
        assertTrue(first.termination.isDone)
        assertTrue(another.opened!!.isSuccess)
    }
}
