package com.hanversion.bilimusic.android.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.hanversion.bilimusic.android.core.userMessage
import com.hanversion.bilimusic.android.data.AuthRepository
import com.hanversion.bilimusic.android.data.BiliApi
import com.hanversion.bilimusic.android.data.DownloadManager
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.ui.components.AddToPlaylistSheet
import com.hanversion.bilimusic.android.ui.components.LoginSheet
import com.hanversion.bilimusic.android.ui.components.MiniPlayer
import com.hanversion.bilimusic.android.ui.components.QueueSheet
import com.hanversion.bilimusic.android.ui.components.TrackActionSheet
import com.hanversion.bilimusic.android.ui.navigation.CategoriesRoute
import com.hanversion.bilimusic.android.ui.navigation.FavoriteRoute
import com.hanversion.bilimusic.android.ui.navigation.HomeRoute
import com.hanversion.bilimusic.android.ui.navigation.LibraryRoute
import com.hanversion.bilimusic.android.ui.navigation.PlaylistRoute
import com.hanversion.bilimusic.android.ui.navigation.PodcastsRoute
import com.hanversion.bilimusic.android.ui.navigation.SearchRoute
import com.hanversion.bilimusic.android.ui.navigation.SearchType
import com.hanversion.bilimusic.android.ui.navigation.SettingsRoute
import com.hanversion.bilimusic.android.ui.navigation.UserRoute
import com.hanversion.bilimusic.android.ui.screens.CategoriesScreen
import com.hanversion.bilimusic.android.ui.screens.FavoriteFolderScreen
import com.hanversion.bilimusic.android.ui.screens.HomeScreen
import com.hanversion.bilimusic.android.ui.screens.LibraryScreen
import com.hanversion.bilimusic.android.ui.screens.NowPlayingScreen
import com.hanversion.bilimusic.android.ui.screens.PlaylistDetailScreen
import com.hanversion.bilimusic.android.ui.screens.PodcastsScreen
import com.hanversion.bilimusic.android.ui.screens.SearchScreen
import com.hanversion.bilimusic.android.ui.screens.SettingsScreen
import com.hanversion.bilimusic.android.ui.screens.UserSpaceScreen
import kotlinx.coroutines.launch

private data class TopLevelTab(val route: Any, val label: String, val icon: ImageVector)

private val topLevelTabs = listOf(
    TopLevelTab(HomeRoute, "首页", Icons.Rounded.Home),
    TopLevelTab(PodcastsRoute, "播客", Icons.Rounded.Podcasts),
    TopLevelTab(LibraryRoute, "资料库", Icons.Rounded.LibraryMusic),
    TopLevelTab(CategoriesRoute, "分类", Icons.Rounded.GridView),
    TopLevelTab(SettingsRoute, "设置", Icons.Rounded.Settings),
)

/**
 * 应用骨架：底部标签栏 + 迷你播放条 + 导航图，之上叠加全屏播放页与各类面板。
 * 对应 iOS 版 `IOSRootView`。
 */
@Composable
fun BiliMusicRoot(
    player: PlayerController,
    library: LibraryStore,
    auth: AuthRepository,
    downloads: DownloadManager,
    api: BiliApi,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination
    val playerState by player.state.collectAsStateWithLifecycle()
    val playlists by library.playlists.collectAsStateWithLifecycle()
    val favorites by library.favorites.collectAsStateWithLifecycle()
    val authState by auth.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var nowPlayingOpen by rememberSaveable { mutableStateOf(false) }
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    var loginOpen by rememberSaveable { mutableStateOf(false) }
    var actionTrack by remember { mutableStateOf<Track?>(null) }
    var addToPlaylistTrack by remember { mutableStateOf<Track?>(null) }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(Unit) { auth.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!loginOpen && auth.state.value.checkFailed) scope.launch { auth.refresh() }
    }
    LaunchedEffect(Unit) {
        player.toast.collect { snackbarHostState.showSnackbar(it) }
    }

    BackHandler(enabled = nowPlayingOpen) { nowPlayingOpen = false }

    val isTopLevel = destination == null || topLevelTabs.any { destination.hasRoute(it.route::class) }

    val openUser: (Long, String) -> Unit = { mid, name -> navController.navigate(UserRoute(mid, name)) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (isTopLevel) {
                Column {
                    MiniPlayer(
                        state = playerState,
                        onOpen = { nowPlayingOpen = true },
                        onPlayPause = player::togglePlay,
                        onNext = player::next,
                        onQueue = { queueOpen = true },
                    )
                    NavigationBar {
                        topLevelTabs.forEach { tab ->
                            NavigationBarItem(
                                selected = destination?.hasRoute(tab.route::class) == true,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = HomeRoute,
            modifier = Modifier.padding(padding),
        ) {
            composable<HomeRoute> {
                HomeScreen(
                    onOpenSearch = { navController.navigate(SearchRoute()) },
                    onTrackMenu = { actionTrack = it },
                    onOpenUser = openUser,
                )
            }
            composable<PodcastsRoute> {
                PodcastsScreen(
                    onTrackMenu = { actionTrack = it },
                    onOpenUser = openUser,
                    onOpenLogin = { loginOpen = true },
                )
            }
            composable<LibraryRoute> {
                LibraryScreen(
                    onTrackMenu = { actionTrack = it },
                    onOpenPlaylist = { navController.navigate(PlaylistRoute(it)) },
                    onOpenFavorite = { mediaId, title -> navController.navigate(FavoriteRoute(mediaId, title)) },
                    onOpenLogin = { loginOpen = true },
                )
            }
            composable<CategoriesRoute> {
                CategoriesScreen(onSearch = { navController.navigate(SearchRoute(query = it)) })
            }
            composable<SettingsRoute> {
                SettingsScreen(
                    onOpenLogin = { loginOpen = true },
                    onMessage = { message -> scope.launch { snackbarHostState.showSnackbar(message) } },
                )
            }
            composable<SearchRoute> { entry ->
                val route = entry.toRoute<SearchRoute>()
                SearchScreen(
                    initialQuery = route.query,
                    initialType = SearchType.from(route.type),
                    onBack = { navController.popBackStack() },
                    onTrackMenu = { actionTrack = it },
                    onOpenUser = openUser,
                )
            }
            composable<UserRoute> { entry ->
                val route = entry.toRoute<UserRoute>()
                UserSpaceScreen(
                    mid = route.mid,
                    name = route.name,
                    onBack = { navController.popBackStack() },
                    onTrackMenu = { actionTrack = it },
                )
            }
            composable<PlaylistRoute> { entry ->
                val route = entry.toRoute<PlaylistRoute>()
                PlaylistDetailScreen(
                    playlistId = route.id,
                    onBack = { navController.popBackStack() },
                    onTrackMenu = { actionTrack = it },
                )
            }
            composable<FavoriteRoute> { entry ->
                val route = entry.toRoute<FavoriteRoute>()
                FavoriteFolderScreen(
                    mediaId = route.mediaId,
                    title = route.title,
                    onBack = { navController.popBackStack() },
                    onTrackMenu = { actionTrack = it },
                )
            }
        }
    }

    // ---- 叠加层 ----

    AnimatedVisibility(
        visible = nowPlayingOpen,
        enter = slideInVertically(initialOffsetY = { it }),
        exit = slideOutVertically(targetOffsetY = { it }),
    ) {
        NowPlayingScreen(
            onCollapse = { nowPlayingOpen = false },
            onOpenQueue = { queueOpen = true },
            onTrackMenu = { actionTrack = it },
            modifier = Modifier.fillMaxSize(),
        )
    }

    if (queueOpen) {
        QueueSheet(
            state = playerState,
            onDismiss = { queueOpen = false },
            onPlayIndex = { player.playFromQueue(it) },
            onRemove = { player.removeFromQueue(listOf(it.id)) },
            onClear = { player.clearQueue() },
        )
    }

    actionTrack?.let { track ->
        TrackActionSheet(
            track = track,
            isFavorite = favorites.any { it.id == track.id },
            onDismiss = { actionTrack = null },
            onPlay = { player.play(track) },
            onPlayNext = { player.playNext(track) },
            onAddToQueue = { player.addToQueue(track) },
            onAddToPlaylist = { addToPlaylistTrack = track },
            onToggleLike = { player.toggleLike(track) },
            onDownload = {
                if (downloads.isDownloaded(track)) {
                    player.showToast("这首歌已在本地下载")
                } else {
                    downloads.download(track)
                    player.showToast("已开始下载")
                }
            },
            onOpenArtist = if (track.artist.isNotEmpty()) {
                { navController.navigate(SearchRoute(query = track.artist, type = SearchType.USER.value)) }
            } else {
                null
            },
        )
    }

    addToPlaylistTrack?.let { track ->
        AddToPlaylistSheet(
            track = track,
            playlists = playlists,
            authState = authState,
            onDismiss = { addToPlaylistTrack = null },
            onSelectPlaylist = { playlist ->
                library.addTrack(track, playlist.id)
                player.showToast("已添加到「${playlist.name}」")
            },
            onSelectFavorite = { folder ->
                scope.launch {
                    val aid = track.aid?.toLongOrNull()
                    if (aid == null || aid <= 0) {
                        snackbarHostState.showSnackbar("该曲目缺少 aid，无法加入 B 站收藏夹")
                    } else {
                        runCatching { api.addToFolder(aid, folder.id) }
                            .onSuccess { snackbarHostState.showSnackbar("已加入「${folder.title}」") }
                            .onFailure { snackbarHostState.showSnackbar(it.userMessage()) }
                    }
                }
            },
            onCreatePlaylist = { name ->
                val playlist = library.createPlaylist(name)
                library.addTrack(track, playlist.id)
                player.showToast("已创建「${playlist.name}」并添加")
            },
        )
    }

    if (loginOpen) {
        LoginSheet(
            onDismiss = { loginOpen = false },
            onSuccess = {
                loginOpen = false
                scope.launch { snackbarHostState.showSnackbar("登录成功") }
            },
        )
    }
}
