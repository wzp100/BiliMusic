package com.hanversion.bilimusic.android.data

import android.content.Context
import androidx.core.content.edit
import com.hanversion.bilimusic.android.core.BiliError
import com.hanversion.bilimusic.android.model.UserInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

data class AuthState(
    val isLoggedIn: Boolean = false,
    val mid: Long = 0,
    val username: String = "未登录",
    val avatar: String = "",
    val loading: Boolean = true,
    val checkFailed: Boolean = false,
)

@Serializable
private data class CachedUser(val username: String = "", val avatar: String = "")

@Singleton
class AuthRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val api: BiliApi,
) {
    private val session = api.session
    private val prefs = context.getSharedPreferences(CACHE_KEY, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private var revision = 0L
    private val _state = MutableStateFlow(readCached())
    val state: StateFlow<AuthState> = _state.asStateFlow()

    suspend fun refresh() {
        val check = ++revision
        if (!session.cookieJar.hasSession()) {
            setLoggedOut()
            return
        }
        _state.update { it.copy(loading = true, checkFailed = false) }
        try {
            val user = api.nav()
            if (revision != check) return
            if (!user.isLogin) logout()
            else if (user.mid > 0) publish(user)
            else throw BiliError.Decode("未取得账号信息")
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (revision != check) return
            if (error is BiliError.Api && error.code == -101) logout()
            else _state.update { it.copy(loading = false, checkFailed = true) }
        }
    }

    internal fun newLogin() = BiliApi(session.forLogin())

    internal suspend fun confirmLogin(login: BiliApi) {
        val pending = login.session.cookieJar
        val check = revision
        val user = login.verifiedUser()
        currentCoroutineContext().ensureActive()
        if (revision != check) throw BiliError.Unsupported("账号状态已改变，请重新登录")
        session.cookieJar.acceptLogin(pending)
        revision++
        publish(user)
    }

    private fun publish(user: UserInfo) {
        session.apply(user)
        val name = user.uname.ifEmpty { "Bilibili 用户" }
        _state.value = AuthState(true, user.mid, name, user.face, loading = false)
        prefs.edit { putString(CACHE_KEY, json.encodeToString(CachedUser(name, user.face))) }
    }

    fun logout() {
        revision++
        session.clearLoginCookies()
        setLoggedOut()
    }

    private fun setLoggedOut() {
        prefs.edit { remove(CACHE_KEY) }
        session.apply(UserInfo())
        _state.value = AuthState(loading = false)
    }

    private fun readCached(): AuthState {
        val raw = prefs.getString(CACHE_KEY, null)
        val cached = raw?.let { runCatching { json.decodeFromString<CachedUser>(it) }.getOrNull() }
        return AuthState(username = cached?.username ?: "未登录", avatar = cached?.avatar ?: "")
    }

    private companion object {
        const val CACHE_KEY = "bilimusic_user"
    }
}
