package music.bili.app

import android.content.Context
import android.os.Looper
import android.util.AndroidRuntimeException
import android.webkit.WebView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.*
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
class VerificationHostTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var client: MusicClient
    private val directory = Files.createTempDirectory("bm-webview").toFile()

    @Before fun open() {
        val source = File(requireNotNull(System.getProperty("scenario.dir")))
        check(source.copyRecursively(directory, overwrite = true))
        MusicClient.testDirectory = directory
        client = ui.runOnUiThread {
            MusicClient(ApplicationProvider.getApplicationContext()) { error("Unexpected audio request") }
        }
    }

    @After fun close() {
        if (::client.isInitialized) ui.runOnUiThread { client.close() }
        MusicClient.testDirectory = null
        directory.deleteRecursively()
    }

    private fun show(create: (Context) -> WebView) {
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Account(client, create)
            }
        }
        await("auth.captcha")
        press("auth.captcha")
    }

    private fun await(tag: String) {
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun press(tag: String) =
        ui.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()

    @Test fun missingProviderPreservesQrLogin() {
        show { throw AndroidRuntimeException("No WebView installed") }
        await("auth.webview.unavailable")
        ui.onNodeWithTag("auth.status").assertTextEquals("无法打开人机验证")
        ui.onNodeWithTag("auth.challenge", useUnmergedTree = true).assertDoesNotExist()
        ui.onNodeWithText("请启用或更新系统 WebView 后重试，也可选择扫码登录。").performScrollTo().assertIsDisplayed()
        press("auth.qr")
        await("auth.code")
        ui.onNodeWithTag("auth.status").assertTextContains("扫码", substring = true)
        ui.onNodeWithTag("auth.webview.unavailable").assertDoesNotExist()
    }

    @Test fun providerRetryLoadsOnlyTheCurrentChallengeAndReleasesIt() {
        var attempts = 0
        lateinit var page: WebView
        show {
            if (++attempts == 1) throw UnsatisfiedLinkError("WebView provider is unavailable")
            WebView(it).also { created -> page = created }
        }
        await("auth.webview.unavailable")
        ui.onNodeWithTag("auth.challenge", useUnmergedTree = true).assertDoesNotExist()
        press("auth.captcha")
        await("auth.challenge")
        ui.onNodeWithTag("auth.webview.unavailable").assertDoesNotExist()
        ui.onNodeWithTag("auth.status").assertTextEquals("请完成验证")
        ui.runOnUiThread {
            val request = shadowOf(page).lastLoadDataWithBaseURL
            Assert.assertEquals(client.auth?.challenge, request.data)
            Assert.assertTrue(request.data.contains("请完成人机验证"))
            Assert.assertEquals("https://verify.invalid/", request.baseUrl)
            Assert.assertFalse(page.settings.allowFileAccess)
            Assert.assertFalse(page.settings.allowContentAccess)
            Assert.assertEquals(2, attempts)
        }
        press("auth.qr")
        await("auth.code")
        ui.onNodeWithTag("auth.challenge", useUnmergedTree = true).assertDoesNotExist()
        ui.runOnUiThread { Assert.assertTrue(shadowOf(page).wasDestroyCalled()) }
    }
}
