package com.hanversion.bilimusic.android.ui.navigation

import kotlinx.serialization.Serializable

/** 顶层标签页。 */
@Serializable
data object HomeRoute

@Serializable
data object PodcastsRoute

@Serializable
data object LibraryRoute

@Serializable
data object CategoriesRoute

@Serializable
data object SettingsRoute

/** 搜索结果不是常驻导航项，只在主动搜索时进入。 */
@Serializable
data class SearchRoute(val query: String = "", val type: String = "video")

@Serializable
data class UserRoute(val mid: Long, val name: String = "")

@Serializable
data class PlaylistRoute(val id: String)

@Serializable
data class FavoriteRoute(val mediaId: Long, val title: String = "")

enum class SearchType(val value: String, val label: String) {
    VIDEO("video", "视频"),
    USER("user", "UP 主");

    companion object {
        fun from(value: String): SearchType = entries.firstOrNull { it.value == value } ?: VIDEO
    }
}
