package com.hanversion.bilimusic.android.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.hanversion.bilimusic.android.core.BiliSession
import com.hanversion.bilimusic.android.core.PersistentCookieJar
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.ui.components.LoginSheet
import com.hanversion.bilimusic.android.ui.viewmodel.LoginViewModel
import kotlinx.coroutines.flow.first
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class LoginSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test fun smsErrorsKeepTheSheetAndTicketUntilThePhoneChanges() {
        val phone = "12345678901"
        val sends = AtomicInteger()
        val submissions = AtomicInteger()
        val jar = PersistentCookieJar()
        val passport = PersistentCookieJar.PASSPORT
        jar.saveFromResponse(passport, listOf("buvid3", "b_nut").map {
            requireNotNull(Cookie.parse(passport, "$it=test; Domain=.bilibili.com; Path=/"))
        })
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val payload = when (request.url.encodedPath) {
                "/web/generic/country/list" -> """{"code":0,"data":{"common":[]}}"""
                "/x/passport-login/captcha" ->
                    """{"code":0,"data":{"token":"test","type":"geetest","geetest":{"gt":"test","challenge":"test"}}}"""
                "/x/passport-login/web/sms/send" -> {
                    sends.incrementAndGet()
                    """{"code":0,"data":{"captcha_key":"ticket"}}"""
                }
                "/x/passport-login/web/login/sms" -> {
                    val form = request.body as FormBody
                    val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
                    assertEquals(phone, fields["tel"])
                    assertEquals("ticket", fields["captcha_key"])
                    submissions.incrementAndGet()
                    when (fields["code"]) {
                        "000000" -> """{"code":1006,"message":"验证码错误"}"""
                        "111111" -> throw IOException("offline")
                        else -> """{"code":0,"data":{"status":0}}"""
                    }
                }
                else -> throw AssertionError(request.url.encodedPath)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(payload.toResponseBody()).build()
        }.build()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val auth = AuthRepository(context, BiliApi(BiliSession(jar, client)))
        val model = LoginViewModel(auth)
        val open = mutableStateOf(true)
        compose.setContent {
            if (open.value) {
                LaunchedEffect(model) {
                    model.state.first { it.captcha != null }
                    model.finishCaptcha("test", "test", "test", "", "", phone, 1)
                }
                LoginSheet(onDismiss = { open.value = false }, onSuccess = { open.value = false }, viewModel = model)
            }
        }

        compose.onNodeWithText("手机号").performTextInput(phone)
        compose.onNodeWithText("获取验证码").performClick()
        compose.waitUntil(5000) { model.state.value.smsSent }
        val code = compose.onNodeWithText("短信验证码")
        fun submit(digits: String, expected: String) {
            code.performTextReplacement(digits)
            compose.onNodeWithText("登录").assertIsEnabled().performClick()
            compose.waitUntil(5000) { model.state.value.message.contains(expected) }
            compose.onNodeWithText(expected, substring = true).assertExists()
            code.assertTextContains(digits)
            compose.onNodeWithText("登录").assertIsEnabled()
            assertFalse(auth.state.value.isLoggedIn)
            assertFalse(model.state.value.succeeded)
        }
        submit("000000", "验证码错误")
        submit("111111", "网络请求失败")
        submit("222222", "未收到登录凭据")
        assertEquals(1, sends.get())
        assertEquals(3, submissions.get())
        compose.onNodeWithText("手机号").performTextReplacement("12345678902")
        compose.onNodeWithText("登录").assertIsNotEnabled()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.waitUntil(5000) { !open.value }
    }
}
