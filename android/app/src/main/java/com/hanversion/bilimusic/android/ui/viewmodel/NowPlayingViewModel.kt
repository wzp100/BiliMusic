package com.hanversion.bilimusic.android.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.DownloadManager
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.data.LyricCandidate
import com.hanversion.bilimusic.android.data.LyricResult
import com.hanversion.bilimusic.android.data.LyricsProtocol
import com.hanversion.bilimusic.android.data.LyricsService
import com.hanversion.bilimusic.android.data.OfficialSubtitleOption
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.model.VideoComment
import com.hanversion.bilimusic.android.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

internal data class LyricsUiState(
    val key: String? = null,
    val result: LyricResult? = null,
    val loading: Boolean = false,
    val candidates: List<LyricCandidate> = emptyList(),
    val subtitleOptions: List<OfficialSubtitleOption> = emptyList(),
    val loadingOptions: Boolean = false,
    val searching: Boolean = false,
    val searchedFor: String? = null,
    val searchError: String? = null,
    val error: String? = null,
)

internal data class CommentsUiState(
    val items: List<VideoComment> = emptyList(),
    val total: Long = 0,
    val loading: Boolean = false,
    val error: String? = null,
)

internal class LyricsController(
    private val scope: CoroutineScope,
    private val service: LyricsService,
) {
    private val _state = MutableStateFlow(LyricsUiState())
    val state = _state.asStateFlow()
    private var track: Track? = null
    private var load: Job? = null
    private var search: Job? = null
    private var options: Job? = null

    fun show(current: Track) {
        val previous = track
        if (previous?.playbackKey == current.playbackKey) {
            if (previous.title == current.title && previous.artist == current.artist) return
            if (_state.value.result != null) {
                track = current
                return
            }
        }
        track = current
        search?.cancel()
        options?.cancel()
        _state.value = LyricsUiState(key = current.playbackKey)
        request { service.lyric(it) }
    }

    fun retry() {
        val current = track ?: return
        service.clearCache(current)
        request { service.lyric(it) }
    }

    fun initialQuery(current: Track): String {
        val match = _state.value.takeIf { it.key == current.playbackKey }?.result
        if (match != null && match.sourceId.startsWith("oiapi:") && match.trackName.isNotBlank()) return match.trackName
        return LyricsProtocol.queries(current.title).firstOrNull() ?: current.title
    }

    fun openMatch(current: Track) {
        show(current)
        options?.cancel()
        options = scope.launch {
            _state.update { it.copy(loadingOptions = true) }
            val choices = service.officialSubtitleOptions(current)
            ensureActive()
            _state.update { it.copy(subtitleOptions = choices, loadingOptions = false) }
        }
    }

    fun search(keyword: String) {
        val query = keyword.trim()
        if (query.isEmpty()) return
        search?.cancel()
        search = scope.launch {
            _state.update { it.copy(searching = true, candidates = emptyList(), searchedFor = query, searchError = null) }
            try {
                val candidates = service.searchCandidates(query)
                ensureActive()
                _state.update { it.copy(candidates = candidates, searching = false) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                ensureActive()
                _state.update { it.copy(searching = false, searchError = "歌词搜索失败，请检查网络后重试") }
            }
        }
    }

    fun choose(candidate: LyricCandidate) = request(manual = true) { service.chooseCandidate(candidate, it) }

    fun choose(option: OfficialSubtitleOption) = request(manual = true) { service.chooseOfficialSubtitle(option.id, it) }

    private fun request(manual: Boolean = false, fetch: suspend (Track) -> LyricResult?) {
        val current = track ?: return
        load?.cancel()
        load = scope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val result = try {
                fetch(current)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                ensureActive()
                _state.update { it.copy(loading = false, error = "歌词加载失败，请检查网络后重试") }
                return@launch
            }
            ensureActive()
            _state.update {
                it.copy(
                    result = result ?: it.result,
                    loading = false,
                    error = if (manual && result == null) "该版本没有可用歌词，请重新选择" else null,
                )
            }
        }
    }
}

@HiltViewModel
internal class NowPlayingViewModel @Inject constructor(
    val player: PlayerController,
    library: LibraryStore,
    downloads: DownloadManager,
    lyricsService: LyricsService,
    private val api: BiliApi,
) : ViewModel() {
    val favorites = library.favorites
    val settings = library.settings
    val downloadStates = downloads.states
    val lyrics = LyricsController(viewModelScope, lyricsService)
    private val _comments = MutableStateFlow(CommentsUiState())
    val comments = _comments.asStateFlow()
    private var commentRequest: Job? = null

    fun loadComments(track: Track) {
        commentRequest?.cancel()
        commentRequest = viewModelScope.launch {
            _comments.value = CommentsUiState(loading = true)
            if (!track.hasVideo && track.aid.isNullOrBlank()) {
                _comments.value = CommentsUiState(error = "该曲目没有关联视频")
                return@launch
            }
            try {
                val aid = track.aid?.toLongOrNull()?.takeIf { it > 0 } ?: api.detail(track.playableBvid).aid
                val page = api.comments(aid)
                ensureActive()
                _comments.value = CommentsUiState(items = page.items, total = page.total)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _comments.value = CommentsUiState(error = error.userMessage())
            }
        }
    }
}
