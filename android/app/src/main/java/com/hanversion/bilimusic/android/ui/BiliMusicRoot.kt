package com.hanversion.bilimusic.android.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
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
import com.hanversion.bilimusic.android.data.LibraryStore
import com.hanversion.bilimusic.android.model.Track
import com.hanversion.bilimusic.android.player.PlayerController
import com.hanversion.bilimusic.android.ui.components.AddToPlaylistSheet
import com.hanversion.bilimusic.android.ui.components.LoginSheet
import com.hanversion.bilimusic.android.ui.components.MiniPlayer
import com.hanversion.bilimusic.android.ui.components.FloatingBar
import com.hanversion.bilimusic.android.ui.components.QueueSheet
import com.hanversion.bilimusic.android.ui.components.TrackActionSheet
import com.hanversion.bilimusic.android.ui.components.isWideLayout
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

    val isTopLevel = destination == null || topLevelTabs.any { destination.hasRoute(it.route::class) }

    val openUser: (Long, String) -> Unit = { mid, name -> navController.navigate(UserRoute(mid, name)) }

    val currentTab = topLevelTabs.indexOfFirst { destination?.hasRoute(it.route::class) == true }
    val selectTab = { index: Int ->
        navController.navigate(topLevelTabs[index].route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val view = LocalView.current
    val lightBars = !nowPlayingOpen && MaterialTheme.colorScheme.background.luminance() > 0.5f
    SideEffect {
        (view.context as? Activity)?.window?.let { window ->
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = lightBars
            controller.isAppearanceLightNavigationBars = lightBars
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rail = isTopLevel && isWideLayout
        val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val hidden = if (nowPlayingOpen) Modifier.clearAndSetSemantics {} else Modifier
        Scaffold(
            modifier = hidden,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!keyboardVisible && ((isTopLevel && !rail) || playerState.currentTrack != null)) {
                    Column(
                        Modifier.fillMaxWidth().windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                        ).padding(start = 16.dp, end = 16.dp, bottom = 6.dp, top = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        MiniPlayer(
                            state = playerState,
                            onOpen = { nowPlayingOpen = true },
                            onPlayPause = player::togglePlay,
                            onNext = player::next,
                            onQueue = { queueOpen = true },
                            modifier = Modifier.widthIn(max = 560.dp),
                        )
                        if (isTopLevel && !rail) {
                            FloatingBar(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                                Row(Modifier.padding(4.dp).selectableGroup()) {
                                    topLevelTabs.forEachIndexed { index, tab ->
                                        TabItem(tab, currentTab == index, { selectTab(index) }, Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if (rail) {
                    Column(
                        Modifier.width(84.dp).fillMaxHeight().verticalScroll(rememberScrollState())
                            .padding(8.dp).selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                    ) {
                        topLevelTabs.forEachIndexed { index, tab ->
                            TabItem(tab, currentTab == index, { selectTab(index) }, Modifier.fillMaxWidth())
                        }
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                    NavHost(
                        navController = navController,
                        startDestination = HomeRoute,
                        modifier = Modifier.widthIn(max = 1120.dp).fillMaxSize(),
                    ) {
                        composable<HomeRoute> {
                            HomeScreen(
                                onOpenSearch = { navController.navigate(SearchRoute()) },
                                onTrackMenu = { actionTrack = it },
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
                                onOpenSettings = { selectTab(topLevelTabs.indexOfFirst { it.route == SettingsRoute }) },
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
            }
        }
    }

    BackHandler(enabled = nowPlayingOpen) { nowPlayingOpen = false }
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

    Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
        SnackbarHost(snackbarHostState)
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
            onDownload = { player.download(track) },
            onOpenArtist = if (track.artist.isNotEmpty()) {
                {
                    nowPlayingOpen = false
                    navController.navigate(SearchRoute(query = track.artist, type = SearchType.USER.value))
                }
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

@Composable
private fun TabItem(tab: TopLevelTab, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val tint = if (selected) colors.primary else colors.onSurface
    Column(
        modifier.clip(CircleShape)
            .background(if (selected) colors.surfaceVariant else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 52.dp).padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(tab.icon, contentDescription = null, tint = tint, modifier = Modifier.size(23.dp))
        Text(
            tab.label,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            maxLines = 1,
            color = tint,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}
