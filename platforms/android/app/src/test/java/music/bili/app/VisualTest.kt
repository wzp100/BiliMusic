package music.bili.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import kotlin.math.abs

/** CPU-rendered Compose pixels from the pinned Android 35 host image.
 * Reference files are reviewed and checked in. Tests never create them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class VisualTest {
    @get:Rule val ui = createComposeRule()
    private val directory = Files.createTempDirectory("bm-visual").toFile()
    private lateinit var client: MusicClient
    private lateinit var view: View

    private fun render(font: Float = 1f) {
        check(File(requireNotNull(System.getProperty("scenario.dir"))).copyRecursively(directory, true))
        MusicClient.testDirectory = directory
        ui.runOnUiThread {
            client = MusicClient(ApplicationProvider.getApplicationContext()) { error("Unexpected playback") }
        }
        ui.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                MusicApp(client)
            }
        }
        ui.waitUntil(30_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            client.player != null && !client.lyrics?.lines.isNullOrEmpty()
        }
        ui.waitForIdle()
    }
    @After fun close() {
        if (::client.isInitialized) ui.runOnUiThread { client.close() }
        MusicClient.testDirectory = null
        directory.deleteRecursively()
    }
    private fun control(id: String) = ui.onNodeWithTag(id, useUnmergedTree = true).assertIsDisplayed()
    private fun verify(name: String) {
        ui.waitForIdle()
        // PixelCopy waits on a real Surface on API 35. Draw the mounted
        // AndroidComposeView into a native Skia Canvas on the UI thread.
        val bitmap=ui.runOnIdle {
            Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val actual=File(requireNotNull(System.getProperty("screenshots.dir")), "$name.png")
        actual.parentFile!!.mkdirs()
        actual.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        val file=File(requireNotNull(System.getProperty("visual.baseline")), "$name.png")
        check(file.isFile) { "Missing reviewed reference $file. Inspect $actual" }
        val expected=BitmapFactory.decodeFile(file.absolutePath)
        check(expected.width == bitmap.width && expected.height == bitmap.height) { "Viewport changed for $name" }
        // Compare a coarse grid as well as semantics geometry. Allow minor
        // anti-aliasing differences, not clipped/hidden controls or theme drift.
        fun grid(image:Bitmap):IntArray {
            val mini=Bitmap.createScaledBitmap(image,96,96,true)
            return IntArray(96*96).also {mini.getPixels(it,0,96,0,0,96,96)}
        }
        val reference=grid(expected)
        val pixels=grid(bitmap)
        var error=0L
        var changed=0
        for(i in pixels.indices) {
            var difference=0
            for(shift in intArrayOf(0,8,16)) {
                difference+=abs(((reference[i] shr shift) and 255) - ((pixels[i] shr shift) and 255))
            }
            error+=difference
            if(difference>90) changed++
        }
        check(pixels.distinct().size>25) { "Blank render: $name" }
        check(error.toDouble()/pixels.size/3<3.5 && changed.toDouble()/pixels.size<.035) {
            "Visual regression for $name (changed $changed cells). Compare $file and $actual"
        }
    }

    @Test @Config(qualifiers = "w390dp-h844dp-port-notnight-mdpi")
    fun phonePlayer() {
        render()
        control("playback.expanded").performClick()
        val title=control("player.title").fetchSemanticsNode().boundsInRoot
        val seek=control("playback.seek").fetchSemanticsNode().boundsInRoot
        val play=control("playback.resume").fetchSemanticsNode().boundsInRoot
        check(title.bottom<=seek.top && seek.bottom<=play.top && play.width>=44f)
        verify("phone-player")
    }
    @Test @Config(qualifiers = "w360dp-h760dp-port-notnight-mdpi")
    fun largeFontLibrary() {
        render(1.55f)
        control("nav.library").performClick()
        val list=control("playlist.open").fetchSemanticsNode().boundsInRoot
        val mini=control("playback.restore").fetchSemanticsNode().boundsInRoot
        val nav=control("nav.library").fetchSemanticsNode().boundsInRoot
        check(list.bottom <= mini.top && mini.bottom <= nav.top)
        verify("phone-library-large")
    }
    @Test @Config(qualifiers = "w1024dp-h700dp-land-night-mdpi")
    fun tabletLyrics() {
        render()
        control("playback.expanded").performClick()
        val active=control("lyrics.lines").fetchSemanticsNode().boundsInRoot
        val title=control("player.title").fetchSemanticsNode().boundsInRoot
        check(active.left>=title.right && active.height>300f)
        control("playback.seek")
        verify("tablet-lyrics-dark")
    }
}
