package com.hanversion.bilimusic.android.core

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cookie 持久化回归测试。
 *
 * B 站登录态与风控 Cookie 都带 `Domain=.bilibili.com`，
 * 读写往返必须保留域名、HttpOnly、Secure 等属性。
 */
class PersistentCookieJarTest {

    private val api = "https://api.bilibili.com/x/web-interface/nav".toHttpUrl()
    private val www = "https://www.bilibili.com/".toHttpUrl()
    private val passport = "https://passport.bilibili.com/login".toHttpUrl()

    private fun jar(): Pair<PersistentCookieJar, File> {
        val file = File.createTempFile("cookies", ".json")
        file.delete()
        return PersistentCookieJar(file) to file
    }

    private fun parse(url: okhttp3.HttpUrl, setCookie: String): Cookie =
        requireNotNull(Cookie.parse(url, setCookie))

    @Test
    fun roundTripsDomainCookieWithAttributes() {
        val (jar, _) = jar()
        jar.saveFromResponse(
            api,
            listOf(parse(api, "SESSDATA=abc; Domain=.bilibili.com; Path=/; Secure; HttpOnly")),
        )
        val loaded = jar.loadForRequest(api)
        assertEquals(1, loaded.size)
        assertEquals("SESSDATA", loaded.first().name)
        assertEquals("abc", loaded.first().value)
        assertTrue(loaded.first().httpOnly)
        assertTrue(loaded.first().secure)
        assertFalse(loaded.first().hostOnly)
        assertEquals("abc", jar.cookie("SESSDATA"))
    }

    @Test
    fun domainCookieIsSentToAllBilibiliSubdomains() {
        val (jar, _) = jar()
        jar.saveFromResponse(
            api,
            listOf(parse(api, "SESSDATA=abc; Domain=.bilibili.com; Path=/; Secure; HttpOnly")),
        )
        assertEquals(1, jar.loadForRequest(www).size)
        assertEquals(1, jar.loadForRequest(passport).size)
        assertTrue(jar.loadForRequest("https://example.com/".toHttpUrl()).isEmpty())
    }

    @Test
    fun hostOnlyCookieStaysOnItsHost() {
        val (jar, _) = jar()
        jar.saveFromResponse(www, listOf(parse(www, "buvid3=xyz; Path=/")))
        assertEquals(1, jar.loadForRequest(www).size)
        assertTrue(jar.loadForRequest(api).isEmpty())
    }

    @Test
    fun cookiesSurviveRestart() {
        val (jar, file) = jar()
        jar.saveFromResponse(api, listOf(parse(api, "SESSDATA=abc; Domain=.bilibili.com; Path=/")))
        jar.saveFromResponse(www, listOf(parse(www, "buvid3=xyz; Path=/")))

        val restored = PersistentCookieJar(file)
        assertEquals(setOf("SESSDATA", "buvid3"), restored.loadForRequest(www).map { it.name }.toSet())
        assertEquals("abc", restored.cookie("SESSDATA"))
    }

    @Test
    fun expiredCookieIsDropped() {
        val (jar, _) = jar()
        jar.saveFromResponse(
            api,
            listOf(parse(api, "SESSDATA=abc; Domain=.bilibili.com; Path=/; Max-Age=0")),
        )
        assertTrue(jar.loadForRequest(api).isEmpty())
        assertNull(jar.cookie("SESSDATA"))
    }

    @Test
    fun logoutClearsLoginCookiesOnly() {
        val (jar, _) = jar()
        jar.saveFromResponse(
            api,
            listOf(
                parse(api, "SESSDATA=abc; Domain=.bilibili.com; Path=/"),
                parse(api, "bili_jct=csrf; Domain=.bilibili.com; Path=/"),
                parse(api, "buvid3=xyz; Domain=.bilibili.com; Path=/"),
            ),
        )
        jar.clearLoginCookies()
        assertNull(jar.cookie("SESSDATA"))
        assertNull(jar.cookie("bili_jct"))
        assertEquals("xyz", jar.cookie("buvid3"))
    }

    @Test
    fun cancelledLoginNeverChangesTheActiveAccount() {
        val (jar, file) = jar()
        jar.saveFromResponse(api, listOf(
            parse(api, "SESSDATA=active; Domain=.bilibili.com; Path=/; HttpOnly"),
            parse(api, "buvid3=device; Domain=.bilibili.com; Path=/"),
        ))
        val attempt = jar.forLogin()
        assertFalse(attempt.hasSession())
        assertEquals("device", attempt.cookie("buvid3"))
        attempt.saveFromResponse(passport, listOf(parse(passport, "SESSDATA=next; Domain=.bilibili.com; Path=/")))
        assertTrue(attempt.hasSession())
        assertEquals("active", jar.cookie("SESSDATA"))
        assertEquals("active", PersistentCookieJar(file).cookie("SESSDATA"))
        jar.clearLoginCookies()
        assertFalse(PersistentCookieJar(file).hasSession())
    }

    @Test
    fun acceptingLoginReplacesOldAccountAndSurvivesRestart() {
        val (jar, file) = jar()
        jar.saveFromResponse(api, listOf(parse(api, "bili_jct=old; Domain=.bilibili.com; Path=/")))
        val attempt = jar.forLogin()
        attempt.saveFromResponse(passport, listOf(
            parse(passport, "SESSDATA=new; Domain=.bilibili.com; Path=/; Secure; HttpOnly"),
            parse(passport, "DedeUserID=2; Domain=.bilibili.com; Path=/"),
        ))
        jar.acceptLogin(attempt)
        val restored = PersistentCookieJar(file)
        assertTrue(restored.hasSession())
        assertNull(restored.cookie("bili_jct"))
        assertEquals("2", restored.cookie("DedeUserID"))
        assertEquals("new", restored.cookie("SESSDATA"))
    }

    @Test(expected = BiliError.Unsupported::class)
    fun passportOnlySessionCannotAuthenticateApi() {
        val (jar, _) = jar()
        val attempt = jar.forLogin()
        attempt.saveFromResponse(passport, listOf(parse(passport, "SESSDATA=wrong; Path=/")))
        jar.acceptLogin(attempt)
    }
}
