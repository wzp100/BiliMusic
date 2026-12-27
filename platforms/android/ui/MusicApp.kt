package music.bili.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import music.bili.core.*
import music.bili.core.Command
import music.bili.app.AndroidTheme as T

enum class Tab(val label:String, val icon:ImageVector, val tag:String) {
    Discover("发现",Icons.Rounded.Explore,"nav.discover"),
    Search("搜索",Icons.Rounded.Search,"nav.search"),
    Library("资料库",Icons.Rounded.LibraryMusic,"nav.library"),
    Settings("设置",Icons.Rounded.Settings,"nav.settings")
}

sealed interface Panel {
    data object Player : Panel
    data object Queue : Panel
    data object Lyrics : Panel
    data class Comments(val query: String) : Panel
}
enum class Shelf { Playlists, Favorites, Recent, Downloads, Online }

@Stable
class Navigation(private val client:MusicClient) {
    var tab by mutableStateOf(Tab.Discover)
    var panel by mutableStateOf<Panel?>(null)
    var reading by mutableStateOf(false)
    var shelf by mutableStateOf(Shelf.Playlists)
    var playlistId by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    var editing by mutableStateOf<Playlist?>(null)
    var creating by mutableStateOf(false)
    var add by mutableStateOf<Track?>(null)
    var importFolder by mutableStateOf<String?>(null)
    var folderTrack by mutableStateOf<Track?>(null)
    var prompt by mutableStateOf<Pair<String,()->Unit>?>(null)

    fun select(target:Tab) {
        tab=target
        panel=null
        playlistId=null
        importFolder=null
        folderTrack=null
        if (target==Tab.Discover && client.page?.feed != Feed.RANKING) browse(Feed.RANKING)
    }
    fun browse(feed:Feed, text:String="") { client.send(Command.Browse(feed,text)) }
    fun artist(name:String) {
        select(Tab.Search)
        query=name
        browse(Feed.USERS,name)
    }
    fun comments(t:Track) {
        val query = (t.aid ?: t.bvid).trim()
        panel = Panel.Comments(query)
        client.send(Command.CommentPage(query, false))
    }
    fun confirm(label:String, perform:()->Unit) { prompt=Pair(label,perform) }
}

@Composable
internal fun StartupScreen(failure: String? = null, warning: String? = null) {
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
            if (failure == null) {
                CircularProgressIndicator(Modifier.testTag("startup.loading"))
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(failure, Modifier.testTag("startup.failed"), style = MaterialTheme.typography.titleLarge)
                    Text("请检查可用空间和应用访问权限，保留现有数据，关闭应用后重新打开。")
                    if (warning != null) Text(warning, Modifier.testTag("storage.warning"))
                }
            }
        }
    }
}

@Composable
fun MusicApp(c:MusicClient) {
    val nav=remember(c){ Navigation(c) }
    val dark=when(c.settings?.theme) {
        Theme.LIGHT -> false
        Theme.DARK -> true
        else -> isSystemInDarkTheme()
    }
    val colors=if(dark) darkColorScheme(primary=T.colorNightAction,background=T.colorDark,surface=T.colorDark,
        surfaceContainer=Color(0xFF24232B),secondary=T.colorAccent)
        else lightColorScheme(primary=T.colorAction,background=T.colorLight,surface=T.colorLight,
            onBackground=T.colorInk,surfaceContainer=Color.White,secondary=T.colorSecondary)
    MaterialTheme(colorScheme=colors) {
        val startup = c.startup
        if (startup != Startup.Ready) {
            StartupScreen((startup as? Startup.Failed)?.reason, c.credentialWarning)
            return@MaterialTheme
        }
        val snack=remember{ SnackbarHostState() }
        LaunchedEffect(c.message) {
            if (c.message.isNotEmpty()) {
                snack.showSnackbar(c.message)
                c.message=""
            }
        }
        if (nav.creating || nav.editing != null) {
            PlaylistEditor(c, nav)
            return@MaterialTheme
        }
        BackHandler(nav.panel!=null || nav.playlistId!=null) {
            if(nav.panel!=null) nav.panel=null else nav.playlistId=null
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding()) {
            val rail=maxWidth>=T.layoutCompact
            val wide=rail && (c.settings?.sidebarState==Sidebar.EXPANDED || (maxWidth>=T.layoutWide && c.settings?.sidebarState!=Sidebar.COLLAPSED))
            Scaffold(
                snackbarHost={ SnackbarHost(snack) },
                contentWindowInsets=WindowInsets(0),
                bottomBar={
                    if(nav.panel==null) Column {
                        MiniPlayer(c,nav)
                        if(!rail) NavigationBar(containerColor=MaterialTheme.colorScheme.surface) {
                            Tab.entries.forEach { t ->
                                NavigationBarItem(nav.tab==t,{nav.select(t)},{Icon(t.icon,t.label)},
                                    Modifier.testTag(t.tag),label={Text(t.label)})
                            }
                        }
                    }
                }
            ) { padding ->
                Row(Modifier.padding(padding).fillMaxSize()) {
                    if (rail && nav.panel==null) NavigationRail(Modifier.width(if(wide) T.layoutSidebar else 88.dp)) {
                        Sidebar(c, nav, wide)
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        c.credentialWarning?.let {
                            Text(it, Modifier.padding(T.spacingSmall).testTag("storage.warning"))
                        }
                        AnimatedVisibility(c.pending.isNotEmpty(),enter=fadeIn(),exit=fadeOut()) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().testTag("loading"))
                        }
                        when (val panel = nav.panel) {
                            Panel.Player -> Expanded(c,nav)
                            Panel.Queue -> QueueView(c,nav)
                            Panel.Lyrics -> LyricsPanel(c,nav)
                            is Panel.Comments -> {
                                PanelTitle("评论",nav)
                                OnlineList(c,nav,commentQuery=panel.query)
                            }
                            null -> when(nav.tab) {
                                Tab.Discover -> Discover(c,nav)
                                Tab.Search -> Search(c,nav)
                                Tab.Library -> LibraryView(c,nav)
                                Tab.Settings -> Preferences(c,nav)
                            }
                        }
                    }
                }
            }
        }
        Dialogs(c,nav)
    }
}

@Composable
private fun Sidebar(c: MusicClient, nav: Navigation, wide: Boolean) {
    LazyColumn(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Brand(wide)
            Spacer(Modifier.height(20.dp))
        }
        items(Tab.entries.toList(), key = { it.tag }) { tab ->
            if (wide) NavigationDrawerItem({ Text(tab.label) }, nav.tab == tab, { nav.select(tab) },
                Modifier.padding(6.dp).testTag(tab.tag), icon = { Icon(tab.icon, null) })
            else NavigationRailItem(nav.tab == tab, { nav.select(tab) }, { Icon(tab.icon, null) },
                Modifier.testTag(tab.tag), label = { Text(tab.label) })
        }
        item {
            HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
            Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (wide) Text("我的歌单", Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Action("library.sidebar.create", Icons.Rounded.Add, "新建歌单") {
                    nav.select(Tab.Library)
                    nav.shelf = Shelf.Playlists
                    nav.creating = true
                }
            }
        }
        items(c.library?.playlists.orEmpty(), key = { "playlist-" + it.id }) { entry ->
            val chosen = nav.tab == Tab.Library && nav.playlistId == entry.id
            val color = if (chosen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(T.radiusMedium))
                    .background(color).testTag("library.sidebar.open")
                    .semantics { selected = chosen; if (!wide) contentDescription = entry.name }
                    .clickable {
                        nav.select(Tab.Library)
                        nav.shelf = Shelf.Playlists
                        nav.playlistId = entry.id
                    }.padding(8.dp),
                horizontalArrangement = if (wide) Arrangement.Start else Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Artwork(entry.coverUrl.ifEmpty { entry.tracks.firstOrNull()?.coverUrl.orEmpty() }, 34.dp)
                if (wide) Text(entry.name, Modifier.padding(start = 10.dp), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
fun Brand(wide:Boolean) {
    Row(Modifier.padding(T.spacingMedium),verticalAlignment=Alignment.CenterVertically) {
        Icon(Icons.Rounded.GraphicEq,"BiliMusic",tint=T.colorPrimary,modifier=Modifier.size(34.dp))
        if(wide) Text("BiliMusic",fontSize=22.sp,fontWeight=FontWeight.Black,modifier=Modifier.padding(start=6.dp))
    }
}

@Composable
fun Artwork(url:String,size:Dp=52.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(if(size>110.dp) T.radiusExtraLarge else T.radiusMedium))
        .background(Brush.linearGradient(listOf(T.colorPrimary,T.colorSecondary))),contentAlignment=Alignment.Center) {
        Icon(Icons.Rounded.MusicNote,null,Modifier.fillMaxSize(.5f),tint=Color.White.copy(alpha=.82f))
        if(url.startsWith("https://")) AsyncImage(url,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
    }
}

@Composable
fun Action(id:String,icon:ImageVector,label:String,active:Boolean=false,click:()->Unit) {
    IconButton(click,Modifier.testTag(id).semantics {
        if(id in setOf("playback.shuffle","playback.repeat","playback.mute","lyrics.display","library.favorite")) selected=active
    }) {
        Icon(icon,label,tint=if(active) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }
}
@Composable
fun Heading(text:String) {
    Text(text,modifier=Modifier.padding(horizontal=T.spacingMedium,vertical=T.spacingSmall),
        style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Black)
}
@Composable
fun PanelTitle(title:String,nav:Navigation) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        Action("panel.close",Icons.Rounded.KeyboardArrowDown,"收起"){nav.panel=null}
        Text(title,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
    }
}
@Composable
fun Caption(title:String,subtitle:String,modifier:Modifier=Modifier) {
    Column(modifier.padding(horizontal=10.dp)) {
        Text(title,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
        Text(subtitle,color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}
@Composable
fun Chips(content:@Composable RowScope.()->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=T.spacingMedium),
        horizontalArrangement=Arrangement.spacedBy(T.spacingSmall),verticalAlignment=Alignment.CenterVertically,content=content)
}
@Composable
fun Choice(id:String,label:String,selected:Boolean=false,click:()->Unit) {
    FilterChip(selected,click,{ Text(label) },modifier=Modifier.testTag(id),shape=RoundedCornerShape(50))
}
