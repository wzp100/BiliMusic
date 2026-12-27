package music.bili.app

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import music.bili.core.Command
import music.bili.core.Feed
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h850dp")
class StartupHostTest {
    @get:Rule val ui = createComposeRule()
    private val directory = Files.createTempDirectory("bm-startup").toFile()
    private lateinit var client: MusicClient
    private var terminations = 0

    private fun open(legacy: String = "") {
        File(directory, "legacy.json").writeText(legacy)
        File(directory, "offline.test").writeText("offline-v1")
        client = ui.runOnUiThread {
            MusicClient(ApplicationProvider.getApplicationContext(), directory, autoStart = false,
                onTerminated = { terminations++ }) { error("Unexpected playback") }
        }
    }

    private fun await(condition: () -> Boolean) {
        ui.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    @After fun close() {
        if (::client.isInitialized) ui.runOnUiThread { client.close() }
        directory.deleteRecursively()
    }

    @Test fun firstActionWaitsForAnInitializedEmptyLibrary() {
        open()
        ui.setContent { MusicApp(client) }
        ui.onNodeWithTag("startup.loading").assertIsDisplayed()
        ui.onNodeWithTag("nav.library").assertDoesNotExist()
        ui.onNodeWithTag("playback.restore").assertDoesNotExist()
        ui.runOnUiThread { client.start() }
        await { client.startup == Startup.Ready }
        assertTrue(client.library?.playlists?.isEmpty() == true)
        assertNotNull(client.player)
        assertNull(client.player?.current)
        assertNotNull(client.sync)
        ui.onNodeWithTag("playback.restore").assertIsDisplayed()
        ui.onNodeWithTag("discover.ranking").assertIsDisplayed().performClick()
        await { client.page?.feed == Feed.RANKING && client.pending.isEmpty() }
        assertTrue(client.page!!.tracks.isNotEmpty())
        ui.runOnUiThread { client.close() }
        ui.waitForIdle()
        assertEquals(0, terminations)
    }

    @Test fun databaseOpenFailureLeavesPersistentRecoveryAdvice() {
        // The installation directory is accessible, but the real SQLite
        // worker cannot create its database at this occupied path.
        val obstacle = File(directory, "bilimusic.sqlite3")
        assertTrue(obstacle.mkdir())
        open()
        ui.setContent { MusicApp(client) }
        ui.runOnUiThread { client.start() }
        await { client.startup is Startup.Failed }
        ui.runOnUiThread { client.message = "" }
        ui.onNodeWithTag("startup.failed").assertIsDisplayed().assertTextEquals("无法读写本地资料库")
        ui.onNodeWithText("保留现有数据", substring = true).assertIsDisplayed()
        ui.onNodeWithTag("nav.library").assertDoesNotExist()
        ui.onNodeWithTag("playback.restore").assertDoesNotExist()
        assertEquals(0L, client.send(Command.Next))
        assertEquals(1, terminations)
        assertTrue(obstacle.isDirectory)
    }

    @Test fun malformedLegacyDataIsRecoverable() {
        open(legacy = "{")
        ui.runOnUiThread { client.start() }
        await { client.startup == Startup.Ready }
        assertTrue(client.message.isNotEmpty())
        assertEquals(0, terminations)
        ui.setContent { MusicApp(client) }
        ui.onNodeWithTag("nav.library").assertIsDisplayed().performClick()
        ui.onNodeWithTag("library.playlist.create").assertIsDisplayed()
        ui.onNodeWithTag("startup.failed").assertDoesNotExist()
    }
}
