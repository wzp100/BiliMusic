package com.hanversion.bilimusic.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.DownloadManager
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.ui.BiliMusicRoot
import com.hanversion.bilimusic.android.ui.theme.BiliMusicTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var player: PlayerController

    @Inject
    lateinit var library: LibraryStore

    @Inject
    lateinit var auth: AuthRepository

    @Inject
    lateinit var downloads: DownloadManager

    @Inject
    lateinit var api: BiliApi

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by library.settings.collectAsStateWithLifecycle()
            BiliMusicTheme(themeMode = settings.theme) {
                BiliMusicRoot(
                    player = player,
                    library = library,
                    auth = auth,
                    downloads = downloads,
                    api = api,
                )
            }
        }
    }
}
