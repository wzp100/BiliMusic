package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.ui.viewmodel.SmsTicket
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class LoginProtocolTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun riskPreservesOnlyPassportLinks() {
        val url = "https://passport.bilibili.com/h5-app/passport/risk/verify?tmp_token=example&request_id=1"
        val result = LoginProtocol.login(json("""{"code":0,"data":{"status":2,"url":"$url","message":"请验证"}}"""))
        assertTrue(result is LoginResult.Verify)
        assertEquals(url, (result as LoginResult.Verify).url)
        assertEquals("请验证", result.message)
        val missing = LoginProtocol.login(json("""{"code":-2100,"message":"验证手机号","data":null}"""))
        assertTrue(missing is LoginResult.Verify)
        assertNull((missing as LoginResult.Verify).url)
        assertNull((LoginProtocol.login(json("""{"code":0,"data":{"status":2,"url":"https://example.org"}}"""))
            as LoginResult.Verify).url)
    }

    @Test fun unsafeNavigationIsRejected() {
        listOf("javascript:open()", "file:///android_asset/gt.js", "http://passport.bilibili.com/",
            "https://passport.bilibili.com.evil.test/", "https://evil.test@passport.bilibili.com/",
            "https://passport.bilibili.com:999/", "https://passport.bilibili.com\\@evil.test/",
            "https://passport.bilibili.com@evil.test/").forEach {
            assertFalse(it, LoginProtocol.allowedPage(it))
        }
        assertTrue(LoginProtocol.allowedPage(LoginProtocol.WEB_LOGIN, entry = true))
        assertFalse(LoginProtocol.allowedPage("https://www.bilibili.com/", entry = true))
    }

    @Test fun phoneVerificationIsBoundToThePassportRiskRoute() {
        val base = "https://passport.bilibili.com/h5-app/passport/risk/verify"
        assertNull(LoginProtocol.phoneChallenge("$base?tmp_token=value"))
        assertNull(LoginProtocol.phoneChallenge("https://passport.bilibili.com/login?tmp_code=x&request_id=y"))
        assertNull(LoginProtocol.phoneChallenge("https://example.org/h5-app/passport/risk/verify?tmp_token=x&request_id=y"))
        val challenge = requireNotNull(LoginProtocol.phoneChallenge("$base?tmp_code=one%3D&request_id=two"))
        assertEquals("one=", challenge.temporaryCode)
        assertEquals("two", challenge.requestId)
    }

    @Test fun loginRequiresAccountCheckAndNeverAcceptsAnEmptyResponse() {
        listOf("{}", """{"code":0}""", """{"code":0,"data":{"status":"junk"}}""",
            """{"code":0,"data":{"status":7}}""", """{"code":1006,"message":"验证码不正确"}""")
            .forEach { assertTrue(it, LoginProtocol.login(json(it)) is LoginResult.Failed) }
        assertSame(LoginResult.CheckSession, LoginProtocol.login(json("""{"code":0,"data":{"status":0}}""")))
    }

    @Test fun pollingUsesNestedStatusAndAcceptsBothPendingCodes() {
        fun poll(value: Int) = LoginProtocol.qr(json("""{"code":0,"data":{"code":$value}}"""))
        assertSame(QrPollStatus.Pending, poll(86100))
        assertSame(QrPollStatus.Pending, poll(86101))
        assertSame(QrPollStatus.Scanned, poll(86090))
        assertSame(QrPollStatus.Expired, poll(86038))
        assertSame(QrPollStatus.Confirmed, poll(0))
        assertTrue(LoginProtocol.qr(json("""{"code":0}""")) is QrPollStatus.Failed)
        assertTrue(LoginProtocol.qr(json("""{"code":-400,"data":{"code":0}}""")) is QrPollStatus.Failed)
    }

    @Test fun smsKeyAndPhoneAreBoundToTheSameAttempt() {
        assertThrows(BiliError.Decode::class.java) { LoginProtocol.smsKey(json("""{"code":0,"data":{}}""")) }
        assertThrows(BiliError.Unsupported::class.java) { LoginProtocol.smsKey(json("""{"code":1003}""")) }
        val key = LoginProtocol.smsKey(json("""{"code":0,"data":{"captcha_key":"ticket"}}"""))
        val number = requireNotNull(Country.Mainland.number("12345678901"))
        val ticket = SmsTicket(number, key, 100)
        assertTrue(ticket.matches(Country.Mainland.number("+86 12345678901"), 300099))
        assertFalse(ticket.matches(number, 300100))
        assertFalse(ticket.matches(Country("中国香港", "852").number("12345678901"), 200))
        assertFalse(ticket.matches(Country.Mainland.number("12345678902"), 200))
        assertFalse(ticket.matches(null, 200))
    }

    @Test fun pastedDialCodesAndSeparatorsAreRemovedExactlyOnce() {
        val expected = SmsNumber("86", "13800138000")
        listOf("13800138000", "138 0013 8000", "138-0013-8000", "(+86) 138 0013 8000",
            "0086 13800138000", "8613800138000", "＋８６ １３８００１３８０００").forEach {
            assertEquals(it, expected, Country.Mainland.number(it))
        }
        assertEquals(SmsNumber("1", "2025550123"), Country("美国", "1").number("+1 (202) 555-0123"))
        assertEquals(SmsNumber("852", "86123456"), Country("中国香港", "852").number("86123456"))
    }

    @Test fun rejectMismatchedPrefixesAndMalformedNumbersWithoutTruncating() {
        listOf("", "123", "23800138000", "138001380001", "+1 13800138000", "00852 13800138000",
            "+868613800138000", "138abc00138000", "+86+13800138000", "13800138000转123")
            .forEach { assertNull(it, Country.Mainland.number(it)) }
        assertNull(Country("美国", "1").number("+86 13800138000"))
        assertNull(Country("中国香港", "852").number("123456789012345678"))
    }

    @Test fun webLoginFiltersCookiesAndKeepsEncodedValues() {
        assertTrue(LoginProtocol.webCookies("sid=other; unknown=v").isEmpty())
        val result = LoginProtocol.webCookies("SESSDATA=abc%2C123==; bili_jct=x; other=z")
        assertEquals(setOf("SESSDATA", "bili_jct"), result.map { it.name }.toSet())
        assertEquals("abc%2C123==", result.first().value)
        assertTrue(result.all { it.secure })
        assertTrue(result.first().httpOnly)
    }
}
