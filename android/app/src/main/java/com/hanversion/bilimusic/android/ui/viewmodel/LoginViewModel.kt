package com.hanversion.bilimusic.android.ui.viewmodel

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.core.PersistentCookieJar
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.CaptchaChallenge
import com.hanversion.bilimusic.android.data.Country
import com.hanversion.bilimusic.android.data.LoginProtocol
import com.hanversion.bilimusic.android.data.LoginResult
import com.hanversion.bilimusic.android.data.QrPollStatus
import com.hanversion.bilimusic.android.data.SmsNumber
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LoginViewModel @Inject constructor(private val auth: AuthRepository) : ViewModel() {
    enum class Mode(val label: String) { SMS("验证码"), PASSWORD("密码"), QR("扫码") }
    enum class QrPhase { LOADING, WAITING, SCANNED, FAILED }
    enum class Action { SEND, LOGIN, CHECK }

    class WebPage(val url: String, val seed: List<String>)

    data class UiState(
        val mode: Mode = Mode.SMS,
        val qrPhase: QrPhase = QrPhase.LOADING,
        val qrUrl: String = "",
        val qrSecondsLeft: Int = QR_TTL_SECONDS,
        val captcha: CaptchaChallenge? = null,
        val captchaLoading: Boolean = false,
        val captchaAction: Action? = null,
        val countries: List<Country> = emptyList(),
        val smsSent: Boolean = false,
        val smsCooldown: Int = 0,
        val action: Action? = null,
        val message: String = "",
        val messageIsInfo: Boolean = false,
        val verification: LoginResult.Verify? = null,
        val webPage: WebPage? = null,
        val retryCheck: Boolean = false,
        val succeeded: Boolean = false,
    ) {
        val submitting get() = action != null || captchaLoading
        val verifyingPhone get() = verification?.phone != null
    }

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()
    private lateinit var api: BiliApi
    private var qrJob: Job? = null
    private var captchaJob: Job? = null
    private var submitJob: Job? = null
    private var cooldownJob: Job? = null
    private var countriesJob: Job? = null
    private var sms: SmsTicket? = null
    private var captchaNumber: SmsNumber? = null
    private var smsSession: BiliApi? = null
    private var verificationKey: String? = null
    private var resendAt = 0L

    fun start() {
        api = auth.newLogin()
        loadCountries()
        if (state.value.mode == Mode.QR) startQr()
        if (resendAt > SystemClock.elapsedRealtime()) startCooldown()
    }

    fun cancel() {
        qrJob?.cancel()
        captchaJob?.cancel()
        submitJob?.cancel()
        cooldownJob?.cancel()
        countriesJob?.cancel()
        verificationKey = null
        clearSms()
        api.session.cookieJar.clear()
        _state.update { UiState(mode = it.mode, countries = it.countries) }
    }

    fun setMode(mode: Mode) {
        if (state.value.mode == mode || state.value.submitting) return
        qrJob?.cancel()
        captchaJob?.cancel()
        verificationKey = null
        if (state.value.retryCheck || state.value.verification != null) clearSms()
        if (mode != Mode.QR) api = (if (mode == Mode.SMS) smsSession else null) ?: auth.newLogin()
        _state.update {
            UiState(mode = mode, countries = it.countries, smsCooldown = it.smsCooldown, smsSent = mode == Mode.SMS && sms != null)
        }
        if (mode == Mode.QR) startQr()
    }

    fun restart() {
        if (state.value.submitting) return
        cancel()
        start()
    }

    fun refreshQr() {
        if (state.value.mode == Mode.QR && !state.value.submitting) startQr()
    }

    private fun startQr() {
        qrJob?.cancel()
        val login = auth.newLogin()
        api = login
        qrJob = viewModelScope.launch {
            while (isActive) {
                _state.update { it.copy(qrPhase = QrPhase.LOADING, qrUrl = "", message = "", retryCheck = false) }
                try {
                    val qr = login.generateQrCode()
                    val expires = SystemClock.elapsedRealtime() + QR_TTL_SECONDS * 1000L
                    _state.update { it.copy(qrPhase = QrPhase.WAITING, qrUrl = qr.url, qrSecondsLeft = QR_TTL_SECONDS) }
                    var failures = 0
                    while (isActive) {
                        delay(2000)
                        val left = secondsLeft(expires)
                        if (left == 0) break
                        _state.update { it.copy(qrSecondsLeft = left) }
                        val result = try {
                            login.pollQrCode(qr.key).also { failures = 0 }
                        } catch (error: BiliError.Transport) {
                            if (++failures >= 3) throw error
                            continue
                        }
                        when (result) {
                            QrPollStatus.Pending -> Unit
                            QrPollStatus.Scanned -> _state.update { it.copy(qrPhase = QrPhase.SCANNED) }
                            QrPollStatus.Confirmed -> {
                                _state.update { it.copy(qrUrl = "") }
                                checkLogin()
                                return@launch
                            }
                            QrPollStatus.Expired -> break
                            is QrPollStatus.Failed -> throw BiliError.Unsupported(result.message)
                        }
                    }
                    delay(600)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    _state.update { it.copy(qrPhase = QrPhase.FAILED, qrUrl = "", message = error.userMessage()) }
                    return@launch
                }
            }
        }
    }

    private fun loadCaptcha(action: Action, number: SmsNumber? = null) {
        if (state.value.submitting) return
        captchaJob?.cancel()
        captchaNumber = number
        _state.update { it.copy(captchaLoading = true, captcha = null, captchaAction = action, message = "") }
        captchaJob = viewModelScope.launch {
            try {
                val challenge = api.loginCaptcha(state.value.verifyingPhone)
                _state.update { it.copy(captcha = challenge, captchaLoading = false) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                captchaNumber = null
                _state.update { it.copy(captchaLoading = false, captchaAction = null) }
                showError(error.userMessage())
            }
        }
    }

    fun finishCaptcha(
        challenge: String, validate: String, securityCode: String,
        username: String, password: String,
    ) {
        val current = state.value
        val action = current.captchaAction ?: return
        val captcha = current.captcha?.copy(challenge = challenge) ?: return
        val number = captchaNumber
        dismissCaptcha()
        if (validate.isBlank() || challenge.isBlank()) return showError("未取得人机验证结果，请重试")
        val seccode = securityCode.ifEmpty { "$validate|jordan" }
        submit(action) {
            if (action == Action.LOGIN) {
                handleResult(api.loginWithPassword(username.trim(), password, captcha, validate, seccode))
            } else {
                val phone = current.verification?.phone
                if (phone != null) {
                    verificationKey = api.sendVerificationSms(phone, captcha, validate, seccode)
                } else {
                    if (number == null) throw BiliError.Unsupported("请重新输入手机号并获取验证码")
                    val key = api.sendLoginSms(number, captcha, validate, seccode)
                    sms = SmsTicket(number, key, SystemClock.elapsedRealtime())
                    smsSession = api
                }
                resendAt = SystemClock.elapsedRealtime() + 60_000
                _state.update {
                    it.copy(smsSent = true, messageIsInfo = true,
                        message = if (phone == null) "验证码已发送，5 分钟内有效" else "验证码已发送至绑定手机")
                }
                startCooldown()
            }
        }
    }

    fun dismissCaptcha(message: String = "") {
        captchaNumber = null
        _state.update { it.copy(captcha = null, captchaAction = null, message = message, messageIsInfo = false) }
    }

    fun loginWithPassword(username: String, password: String) {
        if (username.isBlank() || password.isEmpty()) return showError("请输入账号和密码")
        loadCaptcha(Action.LOGIN)
    }

    fun phoneChanged(tel: String, country: Country) {
        if (sms != null && sms?.number == country.number(tel)) return
        clearSms()
        _state.update { it.copy(smsSent = false, message = "", retryCheck = false, verification = null) }
    }

    private fun clearSms() {
        captchaNumber = null
        sms = null
        smsSession = null
    }

    fun sendSms(tel: String, country: Country) {
        if (state.value.smsCooldown > 0) return
        if (state.value.verifyingPhone) return loadCaptcha(Action.SEND)
        val number = country.number(tel) ?: return showError(
            if (country.dialCode == Country.Mainland.dialCode) "请输入 11 位中国大陆手机号，其他地区请先切换区号"
            else "请检查手机号和所选区号 +${country.dialCode} 是否匹配"
        )
        loadCaptcha(Action.SEND, number)
    }

    fun loginWithSms(tel: String, country: Country, code: String) {
        if (code.isBlank()) return showError("请输入短信验证码")
        val phone = state.value.verification?.phone
        if (phone != null) {
            val key = verificationKey ?: return showError("请先获取手机验证码")
            submit(Action.LOGIN) {
                api.verifyPhone(phone, key, code)
                confirm()
            }
            return
        }
        val ticket = sms
        if (ticket == null || !ticket.matches(country.number(tel), SystemClock.elapsedRealtime())) {
            clearSms()
            _state.update { it.copy(smsSent = false) }
            return showError("请为当前手机号重新获取验证码")
        }
        submit(Action.LOGIN) {
            handleResult(api.loginWithSms(ticket.number, code, ticket.key))
        }
    }

    private fun startCooldown() {
        cooldownJob?.cancel()
        cooldownJob = viewModelScope.launch {
            while (isActive) {
                val left = secondsLeft(resendAt)
                _state.update { it.copy(smsCooldown = left) }
                if (left == 0) break
                delay(1000)
            }
        }
    }

    private fun secondsLeft(deadline: Long) =
        ((deadline - SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0).toInt()

    fun openWeb(verification: LoginResult.Verify? = null) {
        qrJob?.cancel()
        captchaJob?.cancel()
        val target = verification?.url ?: LoginProtocol.WEB_LOGIN
        if (verification != state.value.verification) {
            clearSms()
            verificationKey = null
        }
        val seed = api.session.cookieJar.loadForRequest(PersistentCookieJar.PASSPORT)
            .filter { it.name !in PersistentCookieJar.LOGIN_COOKIES }.map { it.toString() }
        _state.update {
            it.copy(webPage = WebPage(target, seed), verification = verification,
                captcha = null, captchaLoading = false, captchaAction = null, message = "", retryCheck = false,
                smsSent = if (verification != null) verificationKey != null else sms != null)
        }
    }

    fun closeWeb() {
        if (state.value.succeeded) return
        submitJob?.cancel()
        _state.update {
            it.copy(webPage = null, action = null, retryCheck = false,
                message = it.verification?.message.orEmpty(), messageIsInfo = true)
        }
        if (state.value.mode == Mode.QR) startQr()
    }

    fun checkWeb(header: String) {
        if (state.value.webPage == null || state.value.submitting) return
        val cookies = LoginProtocol.webCookies(header)
        if (cookies.isEmpty()) return showError("还未收到登录结果，请在本页完成验证后重试")
        val webLogin = auth.newLogin()
        webLogin.session.cookieJar.saveFromResponse(PersistentCookieJar.NAV, cookies)
        submit(Action.CHECK) { confirm(webLogin) }
    }

    fun checkLogin() {
        submit(Action.CHECK) { confirm() }
    }

    private suspend fun handleResult(result: LoginResult) {
        when (result) {
            LoginResult.CheckSession -> confirm()
            is LoginResult.Verify -> openWeb(result)
            is LoginResult.Failed -> throw BiliError.Unsupported(result.message)
        }
    }

    private suspend fun confirm(login: BiliApi = api) {
        _state.update { it.copy(action = Action.CHECK, retryCheck = login.session.cookieJar.hasSession()) }
        auth.confirmLogin(login)
        _state.update { it.copy(succeeded = true, retryCheck = false, webPage = null, message = "") }
    }

    private fun submit(action: Action, block: suspend () -> Unit) {
        if (state.value.submitting || state.value.succeeded) return
        _state.update { it.copy(action = action, message = "", messageIsInfo = false, retryCheck = false) }
        submitJob = viewModelScope.launch {
            try {
                block()
                Log.i("BiliLogin", "mode=${state.value.mode} step=$action result=" + when {
                    state.value.succeeded -> "confirmed"
                    state.value.webPage != null -> "verification"
                    else -> "sent"
                })
                _state.update { it.copy(action = null) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Log.i("BiliLogin", "mode=${state.value.mode} step=${state.value.action} failed=${error.javaClass.simpleName}")
                _state.update { it.copy(action = null, qrPhase = QrPhase.FAILED) }
                showError(error.userMessage())
            }
        }
    }

    private fun showError(message: String) {
        _state.update { it.copy(message = message, messageIsInfo = false) }
    }

    private fun loadCountries() {
        if (state.value.countries.isNotEmpty()) return
        countriesJob = viewModelScope.launch {
            try {
                val list = api.loginCountries()
                _state.update { it.copy(countries = list) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
    }

    private companion object {
        const val QR_TTL_SECONDS = 180
    }
}

internal class SmsTicket(val number: SmsNumber, val key: String, private val issued: Long) {
    fun matches(current: SmsNumber?, now: Long): Boolean =
        number == current && key.isNotBlank() && now - issued in 0L until 300_000L
}
