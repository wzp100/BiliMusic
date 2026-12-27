package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.core.BiliSession
import com.hanversion.bilimusic.android.core.PersistentCookieJar
import com.hanversion.bilimusic.android.core.asObject
import com.hanversion.bilimusic.android.core.string
import kotlinx.serialization.json.JsonObject
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit

sealed interface LoginResult {
    data object CheckSession : LoginResult
    class Verify(val url: String?, val message: String) : LoginResult {
        val phone = url?.let(LoginProtocol::phoneChallenge)
    }
    class Failed(val message: String) : LoginResult
}

class PhoneChallenge(val temporaryCode: String, val requestId: String)

data class Country(val name: String, val dialCode: String) {
    internal fun number(input: String): SmsNumber? {
        val compact = buildString {
            for (ch in input) when {
                ch.isDigit() -> append(ch.digitToInt())
                ch.isWhitespace() || ch in "-‐‑–()（）" -> Unit
                ch in "+＋" && isEmpty() -> append('+')
                else -> return null
            }
        }
        val mainland = dialCode == Mainland.dialCode
        val tel = when {
            compact.startsWith("+$dialCode") -> compact.drop(1 + dialCode.length)
            compact.startsWith("00$dialCode") -> compact.drop(2 + dialCode.length)
            compact.startsWith('+') || compact.startsWith("00") -> return null
            mainland && compact.length == 13 && compact.startsWith(dialCode) -> compact.drop(dialCode.length)
            else -> compact
        }
        if (mainland && (tel.length != 11 || !tel.startsWith('1'))) return null
        if (tel.length < 5 || tel.length + dialCode.length > 15) return null
        return SmsNumber(dialCode, tel)
    }

    companion object {
        val Mainland = Country("中国大陆", "86")
    }
}

internal data class SmsNumber(val dialCode: String, val tel: String) {
    val form get() = mapOf("cid" to dialCode, "tel" to tel, "source" to "main_web", "go_url" to "https://www.bilibili.com")
}

internal object LoginProtocol {
    const val WEB_LOGIN = "${BiliSession.PASSPORT}/h5-app/passport/login"
    private val webHosts = setOf(
        "passport.bilibili.com", "account.bilibili.com", "security.bilibili.com",
        "www.bilibili.com", "m.bilibili.com", "passport.biligame.com",
    )

    fun allowedPage(raw: String, entry: Boolean = false): Boolean {
        if (!raw.startsWith("https://") || raw.any { it <= ' ' || it == '\\' }) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        if (url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        return if (entry) url.host == "passport.bilibili.com" else url.host in webHosts
    }

    fun phoneChallenge(raw: String): PhoneChallenge? {
        if (!allowedPage(raw, entry = true)) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.encodedPath.trimEnd('/') != "/h5-app/passport/risk/verify") return null
        val code = url.queryParameter("tmp_token") ?: url.queryParameter("tmp_code")
        val id = url.queryParameter("request_id")
        if (code.isNullOrBlank() || id.isNullOrBlank()) return null
        return PhoneChallenge(code, id)
    }

    fun checkedData(json: JsonObject): JsonObject {
        val code = json["code"].string().toIntOrNull() ?: throw BiliError.Decode("验证服务响应异常")
        if (code != 0) throw BiliError.Unsupported(json["message"].string().ifBlank { "验证失败（$code）" })
        return json["data"].asObject()
    }

    fun login(json: JsonObject): LoginResult {
        val data = json["data"].asObject()
        val code = json["code"].string().toIntOrNull() ?: return LoginResult.Failed("登录响应无效，请重试")
        val status = data["status"].string().toIntOrNull()
        val message = sequenceOf(data["message"], json["message"]).map { it.string().trim() }
            .firstOrNull { it.isNotEmpty() && it != "0" && it != "OK" }.orEmpty()
        val url = data["url"].string().takeIf { allowedPage(it, entry = true) }
        return when {
            code == -2100 || status == 2 || (url != null && (status != 0 || code != 0)) ->
                LoginResult.Verify(url, message.ifEmpty { "请在 B 站完成手机号验证或绑定" })
            code != 0 -> LoginResult.Failed(message.ifEmpty { "登录失败（$code）" })
            status != null && status != 0 -> LoginResult.Failed(message.ifEmpty { "登录尚未完成（$status）" })
            data.isEmpty() || ("status" in data && status == null) -> LoginResult.Failed("登录响应不完整，请重试")
            else -> LoginResult.CheckSession
        }
    }

    fun smsKey(json: JsonObject): String {
        return checkedData(json)["captcha_key"].string().takeIf { it.isNotBlank() }
            ?: throw BiliError.Decode("未收到短信登录凭据，请重新获取验证码")
    }

    fun qr(json: JsonObject): QrPollStatus {
        val data = json["data"].asObject()
        val outer = json["code"].string().toIntOrNull()
        val status = if (outer == 0) data["code"].string().toIntOrNull() else outer
        return when (status) {
            86100, 86101 -> QrPollStatus.Pending
            86090 -> QrPollStatus.Scanned
            0 -> QrPollStatus.Confirmed
            86038 -> QrPollStatus.Expired
            else -> QrPollStatus.Failed(data["message"].string().ifEmpty { "二维码状态异常，请刷新重试" })
        }
    }

    fun webCookies(header: String, now: Long = System.currentTimeMillis()): List<Cookie> {
        val cookies = header.split(';').mapNotNull { pair ->
            val name = pair.substringBefore('=').trim()
            val value = pair.substringAfter('=', "").trim()
            if (name !in PersistentCookieJar.LOGIN_COOKIES || value.isBlank()) return@mapNotNull null
            runCatching {
                Cookie.Builder().name(name).value(value).hostOnlyDomain(PersistentCookieJar.NAV.host).path("/")
                    .secure().apply { if (name == "SESSDATA") httpOnly() }
                    .expiresAt(now + TimeUnit.DAYS.toMillis(30)).build()
            }.getOrNull()
        }.distinctBy { it.name }
        return cookies.takeIf { list -> list.any { it.name == "SESSDATA" } }.orEmpty()
    }
}
