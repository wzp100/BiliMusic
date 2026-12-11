package com.hanversion.bilimusic.android.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.CaptchaChallenge
import com.hanversion.bilimusic.android.data.Country
import com.hanversion.bilimusic.android.data.LoginResult
import com.hanversion.bilimusic.android.data.QrPollStatus
import com.hanversion.bilimusic.android.model.FavoriteFolder
import com.hanversion.bilimusic.android.model.Track
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 登录状态机：扫码 / 密码 / 短信三种方式。
 *
 * - 扫码：二维码 180 秒后失效，过期或轮询超时后自动换一张，不需要手动刷新。
 * - 密码、短信：先向 B 站申请人机验证参数（极验 gt / challenge），
 *   由 [com.hanversion.bilimusic.android.ui.components.GeetestWebView] 完成验证后提交。
 */
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val api: BiliApi,
    private val auth: AuthRepository,
) : ViewModel() {

    enum class Mode {
        QR,
        PASSWORD,
        SMS;

        val label: String
            get() = when (this) {
                QR -> "扫码"
                PASSWORD -> "密码"
                SMS -> "验证码"
            }
    }

    enum class QrPhase { LOADING, WAITING, SCANNED, SUCCEEDED }

    data class UiState(
        val mode: Mode = Mode.QR,
        val qrPhase: QrPhase = QrPhase.LOADING,
        val qrUrl: String = "",
        val qrSecondsLeft: Int = QR_TTL_SECONDS,
        val qrRefreshes: Int = 0,
        val captcha: CaptchaChallenge? = null,
        val captchaLoading: Boolean = false,
        val captchaVerified: Boolean = false,
        val countries: List<Country> = emptyList(),
        val smsSent: Boolean = false,
        val smsCooldown: Int = 0,
        val submitting: Boolean = false,
        val message: String = "",
        val messageIsInfo: Boolean = false,
        val succeeded: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var qrJob: Job? = null
    private var captchaJob: Job? = null
    private var cooldownJob: Job? = null
    private var validate = ""
    private var seccode = ""
    private var smsCaptchaKey = ""
    private var countriesLoaded = false

    fun start() {
        _state.update { it.copy(succeeded = false, message = "") }
        loadCountries()
        if (_state.value.mode == Mode.QR) startQr() else loadCaptcha()
    }
    fun cancel() {
        stopQr()
        cancelCaptcha()
        cooldownJob?.cancel()
        cooldownJob = null
    }

    fun setMode(mode: Mode) {
        if (_state.value.mode == mode) return
        _state.update { it.copy(mode = mode, message = "", smsSent = false) }
        if (mode == Mode.QR) {
            cancelCaptcha()
            startQr()
        } else {
            stopQr()
            loadCaptcha()
        }
    }

    // MARK: - 扫码

    fun refreshQr() {
        if (_state.value.mode == Mode.QR) startQr()
    }

    private fun startQr() {
        qrJob?.cancel()
        _state.update { it.copy(qrPhase = QrPhase.LOADING, qrSecondsLeft = QR_TTL_SECONDS) }
        qrJob = viewModelScope.launch {
            while (isActive) {
                val code = try {
                    api.generateQrCode()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    _state.update { it.copy(message = error.userMessage()) }
                    delay(QR_RETRY_DELAY)
                    continue
                }
                _state.update {
                    it.copy(
                        qrPhase = QrPhase.WAITING,
                        qrUrl = code.url,
                        qrSecondsLeft = QR_TTL_SECONDS,
                        message = "",
                    )
                }
                if (pollUntilDone(code.key)) {
                    _state.update { it.copy(qrPhase = QrPhase.SUCCEEDED, succeeded = true) }
                    auth.refresh()
                    return@launch
                }
                // 二维码过期或轮询超时：自动换一张，不需要手动刷新。
                _state.update { it.copy(qrPhase = QrPhase.LOADING, qrRefreshes = it.qrRefreshes + 1) }
                delay(QR_REFRESH_DELAY)
            }
        }
    }

    /** 轮询到确认登录返回 true；过期、失效或超时返回 false。 */
    private suspend fun pollUntilDone(key: String): Boolean {
        var waited = 0
        while (waited < QR_TTL_SECONDS) {
            delay(POLL_INTERVAL_MS)
            waited += (POLL_INTERVAL_MS / 1000).toInt()
            _state.update { it.copy(qrSecondsLeft = (QR_TTL_SECONDS - waited).coerceAtLeast(0)) }
            // 网络抖动：继续轮询直到超时。
            val status = runCatching { api.pollQrCode(key) }.getOrNull() ?: continue
            when (status) {
                is QrPollStatus.Pending -> _state.update { it.copy(qrPhase = QrPhase.WAITING) }
                is QrPollStatus.Scanned -> _state.update { it.copy(qrPhase = QrPhase.SCANNED) }
                is QrPollStatus.Confirmed -> return true
                is QrPollStatus.Expired, is QrPollStatus.Failed -> return false
            }
        }
        return false
    }

    private fun stopQr() {
        qrJob?.cancel()
        qrJob = null
    }

    // MARK: - 人机验证

    fun loadCaptcha() {
        captchaJob?.cancel()
        validate = ""
        seccode = ""
        _state.update { it.copy(captchaLoading = true, captcha = null, captchaVerified = false) }
        captchaJob = viewModelScope.launch {
            try {
                val challenge = api.loginCaptcha()
                _state.update { it.copy(captcha = challenge, captchaLoading = false) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(captchaLoading = false, message = error.userMessage()) }
            }
        }
    }

    fun onGeetestSuccess(validateValue: String, seccodeValue: String) {
        validate = validateValue
        seccode = seccodeValue.ifEmpty { "$validateValue|jordan" }
        _state.update { it.copy(captchaVerified = true, message = "") }
    }

    fun onGeetestFailed(message: String) {
        validate = ""
        seccode = ""
        _state.update { it.copy(captchaVerified = false, message = message) }
    }

    private fun cancelCaptcha() {
        captchaJob?.cancel()
        captchaJob = null
        validate = ""
        seccode = ""
        _state.update { it.copy(captcha = null, captchaLoading = false, captchaVerified = false) }
    }

    private fun requireCaptcha(): CaptchaChallenge? {
        val captcha = _state.value.captcha
        if (captcha == null || validate.isEmpty()) {
            _state.update { it.copy(message = "请先完成人机验证") }
            return null
        }
        return captcha
    }

    // MARK: - 密码登录

    fun loginWithPassword(username: String, password: String) {
        if (username.isBlank() || password.isEmpty()) {
            _state.update { it.copy(message = "请输入账号和密码") }
            return
        }
        val captcha = requireCaptcha() ?: return
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, message = "") }
            val result = runCatching {
                api.loginWithPassword(username.trim(), password, captcha, validate, seccode)
            }.getOrElse { LoginResult(false, it.userMessage()) }
            handleResult(result)
        }
    }

    // MARK: - 短信登录

    fun sendSms(tel: String, cid: Int) {
        if (tel.isBlank()) {
            _state.update { it.copy(message = "请输入手机号") }
            return
        }
        val captcha = requireCaptcha() ?: return
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, message = "") }
            try {
                smsCaptchaKey = api.sendLoginSms(tel.trim(), cid, captcha, validate, seccode)
                validate = ""
                seccode = ""
                _state.update {
                    it.copy(
                        submitting = false,
                        smsSent = true,
                        captcha = null,
                        captchaVerified = false,
                        message = "验证码已发送，5 分钟内有效",
                        messageIsInfo = true,
                    )
                }
                startCooldown()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.update { it.copy(submitting = false, message = error.userMessage()) }
                loadCaptcha()
            }
        }
    }

    fun loginWithSms(tel: String, cid: Int, code: String) {
        if (smsCaptchaKey.isEmpty()) {
            _state.update { it.copy(message = "请先获取短信验证码") }
            return
        }
        if (tel.isBlank() || code.isBlank()) {
            _state.update { it.copy(message = "请输入手机号和验证码") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(submitting = true, message = "") }
            val result = runCatching {
                api.loginWithSms(tel.trim(), cid, code.trim(), smsCaptchaKey)
            }.getOrElse { LoginResult(false, it.userMessage()) }
            handleResult(result)
        }
    }

    private fun startCooldown() {
        cooldownJob?.cancel()
        cooldownJob = viewModelScope.launch {
            for (seconds in SMS_COOLDOWN_SECONDS downTo 0) {
                _state.update { it.copy(smsCooldown = seconds) }
                delay(1000)
            }
        }
    }

    // MARK: - 公共

    private suspend fun handleResult(result: LoginResult) {
        if (result.success) {
            _state.update { it.copy(submitting = false, succeeded = true, message = "") }
            auth.refresh()
            return
        }
        _state.update { it.copy(submitting = false, message = result.message) }
        // 登录密钥与验证结果基本是一次性的，失败后换一组人机验证。
        if (!result.needRiskVerify) loadCaptcha()
    }

    private fun loadCountries() {
        if (countriesLoaded) return
        countriesLoaded = true
        viewModelScope.launch {
            val list = runCatching { api.loginCountries() }.getOrDefault(emptyList())
            _state.update { it.copy(countries = list) }
        }
    }

    private companion object {
        /** B 站二维码有效期，实测约 180 秒。 */
        const val QR_TTL_SECONDS = 180
        const val POLL_INTERVAL_MS = 2_000L
        const val QR_REFRESH_DELAY = 600L
        const val QR_RETRY_DELAY = 3_000L
        const val SMS_COOLDOWN_SECONDS = 60
    }
}

/** 添加到歌单面板里的 B 站云收藏夹列表。 */
@HiltViewModel
class AddToPlaylistViewModel @Inject constructor(
    private val api: BiliApi,
) : ViewModel() {

    private val _folders = MutableStateFlow<List<FavoriteFolder>>(emptyList())
    val folders: StateFlow<List<FavoriteFolder>> = _folders.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private var loadedMid: Long = 0

    fun load(mid: Long) {
        if (mid <= 0 || mid == loadedMid) return
        loadedMid = mid
        viewModelScope.launch {
            _loading.value = true
            _folders.value = runCatching { api.folders(mid) }.getOrDefault(emptyList())
            _loading.value = false
        }
    }

    /** 把曲目写入 B 站云收藏夹。 */
    fun addToFavoriteFolder(track: Track, mediaId: Long, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            val aid = track.aid?.toLongOrNull()
            if (aid == null || aid <= 0) {
                onResult("该曲目缺少 aid，无法加入 B 站收藏夹")
                return@launch
            }
            val error = runCatching { api.addToFolder(aid, mediaId) }.exceptionOrNull()
            onResult(error?.message)
        }
    }
}
