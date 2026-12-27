package com.hanversion.bilimusic.android.data

import com.hanversion.bilimusic.android.core.readBundledJson
import kotlinx.serialization.Serializable

@Serializable
internal data class MusicCategory(
    val label: String,
    val keyword: String,
    val symbol: String,
    val palette: List<String>,
)

internal val musicCategories by lazy { readBundledJson<List<MusicCategory>>("music-categories.json") }
