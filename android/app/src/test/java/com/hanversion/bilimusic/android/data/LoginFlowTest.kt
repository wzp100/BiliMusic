package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.core.BiliSession
import com.hanversion.bilimusic.android.core.PersistentCookieJar
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LoginFlowTest {
    private val jar = PersistentCookieJar()
    private val loggedIn = """{"code":0,"data":{"isLogin":true,"mid":42,"uname":"test"}}"""

    private fun client(reply: (String, Map<String, String>) -> String): BiliApi {
        val passport = PersistentCookieJar.PASSPORT
        jar.saveFromResponse(passport, listOf("buvid3", "b_nut").map {
            requireNotNull(Cookie.parse(passport, "$it=example; Domain=.bilibili.com; Path=/"))
        })
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = request.body as? FormBody
            val fields = if (body == null) emptyMap() else (0 until body.size).associate {
                body.name(it) to body.value(it)
            }
            val response = reply(request.url.encodedPath, fields)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(response.toResponseBody()).build()
        }.build()
        return BiliApi(BiliSession(jar, transport))
    }

    private fun sessionCookies() {
        jar.saveFromResponse(PersistentCookieJar.NAV, LoginProtocol.webCookies("SESSDATA=test; DedeUserID=42"))
    }

    @Test fun wrongCodeThenRetryAndCheckWithoutSendingAnotherSms() = runBlocking {
        var sends = 0
        var checks = 0
        val api = client { path, form ->
            when (path) {
                "/x/passport-login/web/sms/send" -> {
                    sends++
                    assertEquals("1", form["cid"])
                    assertEquals("solved", form["challenge"])
                    """{"code":0,"data":{"captcha_key":"ticket"}}"""
                }
                "/x/passport-login/web/login/sms" -> {
                    assertEquals("ticket", form["captcha_key"])
                    if (form["code"] == "000000") """{"code":1006,"message":"验证码错误"}"""
                    else {
                        sessionCookies()
                        """{"code":0,"data":{"status":0}}"""
                    }
                }
                "/x/web-interface/nav" -> {
                    if (++checks == 1) throw IOException("offline")
                    loggedIn
                }
                else -> error(path)
            }
        }
        val captcha = CaptchaChallenge("token", "geetest", "gt", "solved")
        val key = api.sendLoginSms("12345678901", 1, captcha, "v", "s")
        assertTrue(api.loginWithSms("12345678901", 1, "000000", key) is LoginResult.Failed)
        assertSame(LoginResult.CheckSession, api.loginWithSms("12345678901", 1, "123456", key))
        assertTrue(runCatching { api.verifiedUser() }.exceptionOrNull() is BiliError.Transport)
        assertEquals(42L, api.verifiedUser().mid)
        assertEquals(1, sends)
        assertEquals(2, checks)
    }

    @Test fun verificationRequiresAnExplicitSmsAndExchangeBeforeCheckingTheAccount() = runBlocking {
        val url = "https://passport.bilibili.com/h5-app/passport/risk/verify?tmp_token=temp&request_id=req&source=risk"
        val phone = requireNotNull(LoginProtocol.phoneChallenge(url))
        val visited = mutableListOf<String>()
        val api = client { path, form ->
            visited.add(path)
            when (path) {
                "/x/safecenter/captcha/pre" ->
                    """{"code":0,"data":{"recaptcha_type":"geetest","recaptcha_token":"other","gee_gt":"g","gee_challenge":"c"}}"""
                "/x/safecenter/common/sms/send" -> {
                    assertEquals("temp", form["tmp_code"])
                    assertEquals("other", form["recaptcha_token"])
                    assertEquals("loginTelCheck", form["sms_type"])
                    assertFalse(form.containsKey("tel"))
                    """{"code":0,"data":{"captcha_key":"otherTicket"}}"""
                }
                "/x/safecenter/login/tel/verify" -> {
                    assertEquals("req", form["request_id"])
                    assertEquals("otherTicket", form["captcha_key"])
                    assertEquals("456789", form["code"])
                    """{"code":0,"data":{"code":"exchange"}}"""
                }
                "/x/passport-login/web/exchange_cookie" -> {
                    assertEquals(mapOf("source" to "risk", "code" to "exchange"), form)
                    sessionCookies()
                    """{"code":0,"data":{}}"""
                }
                "/x/web-interface/nav" -> loggedIn
                else -> error(path)
            }
        }
        val captcha = api.loginCaptcha(forVerification = true)
        assertEquals(1, visited.size)
        val key = api.sendVerificationSms(phone, captcha, "v", "s")
        assertFalse(jar.hasSession())
        api.verifyPhone(phone, key, "456789")
        assertTrue(api.verifiedUser().isLogin)
        assertEquals(5, visited.size)
    }

    @Test fun noSessionExpiredOrMismatchedUserCannotFinishLogin() = runBlocking {
        var reply = """{"code":-101,"message":"未登录"}"""
        var checks = 0
        val api = client { path, _ ->
            assertEquals("/x/web-interface/nav", path)
            checks++
            reply
        }
        assertTrue(runCatching { api.verifiedUser() }.isFailure)
        assertEquals(0, checks)
        sessionCookies()
        assertTrue(runCatching { api.verifiedUser() }.isFailure)
        reply = """{"code":0,"data":{"isLogin":false}}"""
        assertTrue(runCatching { api.verifiedUser() }.isFailure)
        reply = """{"code":0,"data":{"isLogin":true,"mid":43}}"""
        assertTrue(runCatching { api.verifiedUser() }.isFailure)
        reply = """{"code":0,"data":{"isLogin":true,"mid":0}}"""
        assertTrue(runCatching { api.verifiedUser() }.isFailure)
    }

    @Test fun missingExchangeCodeNeverTriggersExchange() = runBlocking {
        val api = client { path, _ ->
            assertEquals("/x/safecenter/login/tel/verify", path)
            """{"code":0,"data":{}}"""
        }
        val result = runCatching { api.verifyPhone(PhoneChallenge("temp", "req"), "key", "000000") }
        assertTrue(result.exceptionOrNull() is BiliError.Decode)
        assertFalse(jar.hasSession())
    }
}
