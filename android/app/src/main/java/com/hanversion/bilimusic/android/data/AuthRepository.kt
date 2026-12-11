package com.hanversion.bilimusic.android.data

import android.content.Context
import com.hanversion.bilimusic.android.core.BiliSession
import com.hanversion.bilimusic.android.model.UserInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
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
)

@Serializable
private data class CachedUser(val username: String = "", val avatar: String = "")

/** 登录态与账号信息。对应 Electron 端 `AuthContext` 与 Apple 端 `AuthController`。 */
@Singleton
class AuthRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val session: BiliSession,
    private val api: BiliApi,
) {
    private val prefs = context.getSharedPreferences("bilimusic_user", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(readCached())
    val state: StateFlow<AuthState> = _state.asStateFlow()

    suspend fun refresh() {
        try {
            val user = api.nav()
            if (user.isLogin && user.mid > 0) {
                session.apply(user)
                val username = user.uname.ifEmpty { "Bilibili 用户" }
                _state.value = AuthState(
                    isLoggedIn = true,
                    mid = user.mid,
                    username = username,
                    avatar = user.face,
                    loading = false,
                )
                prefs.edit()
                    .putString(CACHE_KEY, json.encodeToString(CachedUser(username, user.face)))
                    .apply()
            } else {
                setLoggedOut()
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            setLoggedOut()
        }
    }

    fun logout() {
        session.clearLoginCookies()
        setLoggedOut()
    }

    private fun setLoggedOut() {
        prefs.edit().remove(CACHE_KEY).apply()
        session.apply(UserInfo())
        _state.update { it.copy(isLoggedIn = false, mid = 0, username = "未登录", avatar = "", loading = false) }
    }

    private fun readCached(): AuthState {
        val raw = prefs.getString(CACHE_KEY, null)
        val cached = raw?.let { runCatching { json.decodeFromString<CachedUser>(it) }.getOrNull() }
        return AuthState(
            isLoggedIn = false,
            username = cached?.username ?: "未登录",
            avatar = cached?.avatar ?: "",
            loading = true,
        )
    }

    private companion object {
        const val CACHE_KEY = "bilimusic_user"
    }
}
