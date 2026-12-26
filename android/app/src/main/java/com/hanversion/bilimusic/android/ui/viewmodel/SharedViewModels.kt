package com.hanversion.bilimusic.android.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.model.FavoriteFolder
import com.hanversion.bilimusic.android.model.Track
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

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
    private var request: Job? = null

    fun load(mid: Long) {
        if (mid == loadedMid) return
        request?.cancel()
        _folders.value = emptyList()
        loadedMid = mid
        if (mid <= 0) {
            _loading.value = false
            return
        }
        request = viewModelScope.launch {
            _loading.value = true
            try {
                _folders.value = api.folders(mid)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                loadedMid = 0
            }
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
