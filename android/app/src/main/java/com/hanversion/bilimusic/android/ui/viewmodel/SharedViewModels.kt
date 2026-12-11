package com.hanversion.bilimusic.android.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.model.FavoriteFolder
import com.hanversion.bilimusic.android.model.Track
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 扫码登录状态机：生成二维码 → 轮询 → 成功后刷新用户信息。 */
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val api: BiliApi,
    private val auth: AuthRepository,
) : ViewModel() {

    enum class Phase { LOADING, WAITING, SCANNED, EXPIRED, SUCCEEDED, FAILED }

    data class UiState(
        val phase: Phase = Phase.LOADING,
        val qrUrl: String = "",
        val message: String = "",
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var pollJob: Job? = null

    fun start() {
        pollJob?.cancel()
        _state.value = UiState(phase = Phase.LOADING)
        pollJob = viewModelScope.launch {
            try {
                val code = api.generateQrCode()
                _state.update { it.copy(phase = Phase.WAITING, qrUrl = code.url) }
                poll(code.key)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _state.update { it.copy(phase = Phase.FAILED, message = error.message ?: "二维码生成失败") }
            }
        }
    }

    fun cancel() {
        pollJob?.cancel()
        pollJob = null
    }

    private suspend fun poll(key: String) {
        var attempts = 0
        while (attempts < MAX_ATTEMPTS) {
            attempts += 1
            delay(POLL_INTERVAL)
            // 网络抖动：继续轮询直到超时。
            val status = runCatching { api.pollQrCode(key) }.getOrNull() ?: continue
            when (status) {
                is com.hanversion.bilimusic.android.data.QrPollStatus.Pending ->
                    _state.update { it.copy(phase = Phase.WAITING) }
                is com.hanversion.bilimusic.android.data.QrPollStatus.Scanned ->
                    _state.update { it.copy(phase = Phase.SCANNED) }
                is com.hanversion.bilimusic.android.data.QrPollStatus.Confirmed -> {
                    _state.update { it.copy(phase = Phase.SUCCEEDED) }
                    auth.refresh()
                    return
                }
                is com.hanversion.bilimusic.android.data.QrPollStatus.Expired -> {
                    _state.update { it.copy(phase = Phase.EXPIRED) }
                    return
                }
                is com.hanversion.bilimusic.android.data.QrPollStatus.Failed -> {
                    _state.update { it.copy(phase = Phase.FAILED, message = status.message) }
                    return
                }
            }
        }
        _state.update { it.copy(phase = Phase.EXPIRED) }
    }

    private companion object {
        const val MAX_ATTEMPTS = 90
        const val POLL_INTERVAL = 2_000L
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
