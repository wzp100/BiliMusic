package music.bili.app

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import org.robolectric.Shadows.shadowOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

// Host smoke tests exercise real Compose controls, JNA and Rust SQLite. The
// connected suite owns media-service and device verification.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h760dp")
class ComposeHostTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var client: MusicClient
    private val directory = Files.createTempDirectory("bilimusic-host").toFile()

    private fun awaitEvent(predicate: () -> Boolean) {
        // The Rust reader posts to a platform Handler. The Robolectric looper
        // and Compose's frame clock are independent.
        ui.waitUntil(30000) {
            shadowOf(Looper.getMainLooper()).idle()
            predicate()
        }
    }

    @Before fun open() {
        File(System.getProperty("fixture.dir"), "library.json").copyTo(File(directory, "legacy.json"))
        File(directory, "offline.test").writeText("offline-v1")
        MusicClient.testDirectory = directory
        ui.runOnUiThread {
            client = MusicClient(ApplicationProvider.getApplicationContext()) {
                throw AssertionError("Unexpected audio request")
            }
        }
        ui.setContent { MusicApp(client) }
        awaitEvent { client.startup != Startup.Opening }
        Assert.assertEquals(Startup.Ready, client.startup)
        Assert.assertNotNull(client.message, client.library)
    }
    @After fun close() {
        if (::client.isInitialized) ui.runOnUiThread { client.close() }
        MusicClient.testDirectory = null
        directory.deleteRecursively()
    }

    private fun pressChip(tag: String) {
        val row = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange) and
            hasAnyDescendant(hasTestTag(tag))
        ui.onNode(row, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().assertIsDisplayed().performClick()
    }

    private fun launchedDocument(action: String): org.robolectric.shadows.ShadowActivity.IntentForResult {
        val app = shadowOf(ApplicationProvider.getApplicationContext<Application>())
        return generateSequence { app.nextStartedActivityForResult }.first { it.intent.action == action }
    }

    private fun returnDocument(requestCode: Int, uri: Uri?) {
        // Model the account editor regaining focus on window return without
        // ever tapping it. Deliver the real registered activity result.
        focusAccount()
        ui.runOnUiThread {
            val activity = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED).single() as ComponentActivity
            Assert.assertTrue(activity.activityResultRegistry.dispatchResult(requestCode,
                if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                uri?.let { Intent().setData(it) }))
        }
        ui.waitForIdle()
        assertNoEditorFocused()
    }

    private fun focusAccount() {
        val account = ui.onNodeWithTag("auth.username", useUnmergedTree = true)
        account.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        account.assertIsFocused()
    }

    private fun assertNoEditorFocused() {
        ui.onAllNodes(hasSetTextAction() and isFocused(), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun libraryPickerAllowsJsonEvenWhenProviderReportsBinary() {
        ui.onNodeWithTag("nav.settings").performClick()
        pressChip("library.playlist.import")
        pressChip("import.open")
        val chooser = launchedDocument(Intent.ACTION_OPEN_DOCUMENT).intent
        Assert.assertEquals("*/*", chooser.type)
        Assert.assertEquals(listOf("*/*"), chooser.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList())
        Assert.assertFalse(chooser.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    }

    @Test fun libraryImportPickerClearsFocusOnCancelAndSuccess() {
        ui.onNodeWithTag("nav.settings").performClick()
        pressChip("library.playlist.import")
        val field = ui.onNodeWithTag("import.text", useUnmergedTree = true)
        field.performScrollTo().performTextReplacement("draft")
        field.assertIsFocused()
        pressChip("import.open")
        returnDocument(launchedDocument(Intent.ACTION_OPEN_DOCUMENT).requestCode, null)
        field.assertTextContains("draft").performScrollTo().performTextReplacement("edited")
        field.assertIsFocused()
        pressChip("import.open")
        assertNoEditorFocused()
        val uri = Uri.parse("content://documents/export.json")
        val text = """[{"name":"Imported","tracks":[]}]"""
        shadowOf(ApplicationProvider.getApplicationContext<Application>().contentResolver)
            .registerInputStream(uri, text.byteInputStream())
        returnDocument(launchedDocument(Intent.ACTION_OPEN_DOCUMENT).requestCode, uri)
        awaitEvent { client.library?.playlists?.any { it.name == "Imported" } == true }
        field.assertDoesNotExist()
        assertNoEditorFocused()
    }

    @Test fun libraryImportKeepsLateWindowFocusOffAccountEditor() {
        ui.onNodeWithTag("nav.settings").performClick()
        pressChip("library.playlist.import")
        pressChip("import.open")
        assertNoEditorFocused()
        val request = launchedDocument(Intent.ACTION_OPEN_DOCUMENT)
        val uri = Uri.parse("content://documents/resumed.json")
        val text = """[{"name":"Reopened","tracks":[]}]"""
        shadowOf(ApplicationProvider.getApplicationContext<Application>().contentResolver)
            .registerInputStream(uri, text.byteInputStream())
        val account = ui.onNodeWithTag("auth.username", useUnmergedTree = true)
        val restore = requireNotNull(account.fetchSemanticsNode().config[SemanticsActions.RequestFocus].action)
        ui.runOnUiThread {
            val activity = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED).single() as ComponentActivity
            activity.window.decorView.dispatchWindowFocusChanged(true)
            Assert.assertTrue(activity.activityResultRegistry.dispatchResult(
                request.requestCode, Activity.RESULT_OK, Intent().setData(uri)))
            // Android can restore focus after delivering the result, before
            // Compose has applied the changes that remove the import field.
            Assert.assertTrue(restore())
        }
        awaitEvent { client.library?.playlists?.any { it.name == "Reopened" } == true }
        ui.waitForIdle()
        ui.onNodeWithTag("import.text", useUnmergedTree = true).assertDoesNotExist()
        assertNoEditorFocused()
        ui.onNode(hasText("资料库") and isFocused(), useUnmergedTree = true).assertIsDisplayed()
        // The import notice is posted after the library update. Wait for its
        // whole lifetime, including the exit animation, so it cannot intercept
        // a tap at the bottom of this compact viewport.
        val notice = ui.onAllNodesWithText("导入完成", useUnmergedTree = true)
        awaitEvent { notice.fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(15_000) {
            ui.mainClock.advanceTimeBy(100L)
            shadowOf(Looper.getMainLooper()).idleFor(100L, java.util.concurrent.TimeUnit.MILLISECONDS)
            client.message.isEmpty() && notice.fetchSemanticsNodes().isEmpty()
        }
        assertNoEditorFocused()
        account.performScrollTo().assertIsDisplayed()
        ui.waitForIdle()
        account.performClick()
        awaitEvent {
            ui.onAllNodes(hasTestTag("auth.username") and isFocused(), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        account.assertIsFocused()
        account.performTextReplacement("listener")
        account.assertIsFocused().assertTextContains("listener")
    }

    @Test fun libraryExportPickerClearsFocusOnCancelAndSuccess() {
        ui.onNodeWithTag("nav.settings").performClick()
        val destination = Uri.parse("content://documents/backup.json")
        val output = ByteArrayOutputStream()
        shadowOf(ApplicationProvider.getApplicationContext<Application>().contentResolver)
            .registerOutputStream(destination, output)
        for (uri in listOf(null, destination)) {
            focusAccount()
            pressChip("library.playlist.export")
            awaitEvent { client.exported != null }
            assertNoEditorFocused()
            val expected = requireNotNull(client.exported)
            focusAccount()
            pressChip("export.save")
            assertNoEditorFocused()
            returnDocument(launchedDocument(Intent.ACTION_CREATE_DOCUMENT).requestCode, uri)
            Assert.assertNull(client.exported)
            if (uri == null) Assert.assertEquals(0, output.size()) else {
                awaitEvent { output.size() > 0 }
                Assert.assertArrayEquals(expected.toByteArray(), output.toByteArray())
            }
            assertNoEditorFocused()
        }
    }

    @Test fun partiallyVisibleAccountRowScrollsBeforeClick() {
        ui.onNodeWithTag("nav.settings").performClick()
        val child = hasAnyDescendant(hasTestTag("auth.sms"))
        val row = ui.onNode(
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange) and child,
            useUnmergedTree = true
        )
        val page = ui.onNode(
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) and child,
            useUnmergedTree = true
        )
        // Expose only the top padding of the row at the bottom of the page.
        // The chip must be brought into view by the real scenario driver.
        val dy = row.fetchSemanticsNode().positionInRoot.y - page.fetchSemanticsNode().boundsInRoot.bottom + 3f
        page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dy) }
        ui.waitForIdle()
        val before = row.fetchSemanticsNode()
        Assert.assertTrue("Row must start clipped: ${before.boundsInRoot}, ${before.size}",
            before.boundsInRoot.height in 1f..(before.size.height / 4f))
        val steps = org.json.JSONObject(
            """{"send":[{"tap":"auth.sms"},{"expect":"请检查国家区号和手机号"}]}"""
        )
        ScenarioDriver(
            ui, { error("No platform interaction expected") },
            pump = { shadowOf(Looper.getMainLooper()).idle() }, timeoutMs = 5_000
        ).run(steps, "send")
        val after = row.fetchSemanticsNode()
        Assert.assertTrue(after.boundsInRoot.height >= after.size.height / 2f)
    }

    @Test fun webDavDoneClearsFocusAndSaveEnablesConnectionTest() {
        ui.onNodeWithTag("nav.settings").performClick()
        val endpoint = "https://sync.bilimusic.invalid/backup"
        val values = listOf("dav.url" to endpoint, "dav.username" to "listener", "dav.password" to "example")
        for ((id, value) in values) {
            val field = ui.onNodeWithTag(id, useUnmergedTree = true).performScrollTo()
            field.assert(hasImeAction(androidx.compose.ui.text.input.ImeAction.Done))
            field.performTextReplacement(value)
            field.assertIsFocused().performImeAction()
            field.assertIsNotFocused()
        }
        // The chip row scrolls horizontally inside the vertical settings page.
        val row = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange) and
            hasAnyDescendant(hasTestTag("sync.configure"))
        ui.onNode(row, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("sync.configure", useUnmergedTree = true).performScrollTo().assertIsDisplayed().performClick()
        awaitEvent { client.sync?.configured == true }
        Assert.assertEquals(endpoint, client.sync?.endpoint)
        Assert.assertEquals("listener", client.sync?.username)
        ui.onNodeWithTag("sync.test", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun scrollingFetchesTheNextPageOnce() {
        ui.onNodeWithTag("nav.search").performClick()
        ui.onNodeWithTag("search.query").performTextReplacement("Long")
        ui.onNodeWithTag("search.video").performClick()
        awaitEvent { client.page?.tracks?.size == 21 && client.pending.isEmpty() }
        Assert.assertTrue(client.page?.hasMore == true)
        val list = ui.onNodeWithTag("catalog.list")
        repeat(5) {
            if (client.page?.hasMore == true) {
                list.performTouchInput { swipeUp() }
                ui.waitForIdle()
            }
        }
        awaitEvent { client.page?.hasMore == false && client.pending.isEmpty() }
        Assert.assertEquals(22, client.page?.tracks?.size)
        Assert.assertEquals("江边", client.page?.tracks?.last()?.title)
        Assert.assertTrue(client.message, client.message.isEmpty())
    }

    @Test fun lateCallbacksAfterTeardownAreIgnored() {
        ui.runOnUiThread {
            client.close()
            client.close()
            Assert.assertEquals(0L, client.send(music.bili.core.Command.CatalogVisibility(false)))
            Assert.assertEquals(0L, client.send(music.bili.core.Command.Next))
        }
    }

    @Test fun playlistEditorRoundTrip() {
        ui.onNodeWithTag("nav.library").performClick()
        ui.onNodeWithTag("playlist.open").assertIsDisplayed()
        ui.onNodeWithTag("library.playlist.create").performClick()
        ui.onNodeWithTag("playlist.name").performTextReplacement("Acoustic")
        ui.onNodeWithTag("playlist.save").performClick()
        awaitEvent { client.library?.playlists?.any { it.name == "Acoustic" } == true }
        ui.onNodeWithText("Acoustic").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w1024dp-h680dp")
    fun tabletSidebarOpensAndCreatesPlaylists() {
        ui.onNodeWithTag("library.sidebar.open").assertIsDisplayed().performClick()
        ui.onNode(hasText("春日现场") and hasAnyAncestor(hasTestTag("playlist.title")),
            useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithTag("library.sidebar.create").performClick()
        ui.onNodeWithTag("playlist.name").performTextReplacement("Ocean")
        ui.onNodeWithTag("playlist.save").performClick()
        awaitEvent { client.library?.playlists?.any { it.name == "Ocean" } == true }
        ui.onAllNodesWithTag("library.sidebar.open").assertCountEquals(2)
    }

    @Test @Config(qualifiers = "w1024dp-h720dp")
    fun changingPlaylistsFromSidebarClearsSelectionForSharedTrack() {
        fun entry(tag: String, name: String) = ui.onNode(
            hasTestTag(tag) and hasAnyDescendant(hasText(name)), useUnmergedTree = true
        )
        ui.onNodeWithTag("library.sidebar.create").performClick()
        ui.onNodeWithTag("playlist.name").performTextReplacement("Ocean")
        ui.onNodeWithTag("playlist.save").performClick()
        awaitEvent { client.library?.playlists?.any { it.name == "Ocean" } == true }
        entry("library.sidebar.open", "春日现场").assertIsDisplayed().performClick()

        // A real shared ID makes an old selection capable of deleting a song
        // from the newly opened list. Create the overlap using the menu.
        ui.onAllNodesWithTag("track.more", useUnmergedTree = true).onFirst().performClick()
        ui.onNodeWithTag("playlist.pick").performClick()
        entry("library.playlist.add", "Ocean").performClick()
        awaitEvent {
            client.library?.playlists?.firstOrNull { it.name == "Ocean" }?.tracks?.singleOrNull()?.title == "青鸟"
        }
        ui.onNodeWithTag("playlist.select").performClick()
        ui.onAllNodesWithTag("playback.play").onFirst().performClick()
        ui.onNodeWithTag("library.playlist.remove").assertIsDisplayed()
        entry("library.sidebar.open", "Ocean").assertIsDisplayed().performClick()
        entry("playlist.title", "Ocean").assertIsDisplayed()
        ui.onNodeWithTag("library.playlist.remove").assertDoesNotExist()
        entry("playlist.select", "选择歌曲").assertIsDisplayed()
        entry("playback.play", "青鸟").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w1024dp-h680dp-night")
    fun wideNavigationAndSettings() {
        ui.onNodeWithTag("nav.settings").performClick()
        ui.onNodeWithTag("settings.theme").performClick()
        awaitEvent { client.settings?.theme == music.bili.core.Theme.DARK }
        ui.onNodeWithTag("settings.sidebar").performClick()
        awaitEvent { client.settings?.sidebarState == music.bili.core.Sidebar.COLLAPSED }
        ui.onNodeWithTag("nav.library").performClick()
        ui.onNodeWithTag("playlist.open").assertIsDisplayed()
    }
}
