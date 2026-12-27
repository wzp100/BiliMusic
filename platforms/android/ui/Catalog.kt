package music.bili.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*
import kotlinx.coroutines.flow.first
import music.bili.core.*
import music.bili.core.Command
import music.bili.app.AndroidTheme as T

@Composable
fun Discover(c:MusicClient,n:Navigation) {
    val feed=c.page?.feed
    Row(verticalAlignment=Alignment.CenterVertically) {
        Heading("发现")
        Spacer(Modifier.weight(1f))
        Action("discover.refresh",Icons.Rounded.Refresh,"刷新"){ if(feed==null) n.browse(Feed.RANKING) else c.send(Command.RefreshCatalog) }
        Action("discover.account",Icons.Rounded.AccountCircle,"账号"){ n.select(Tab.Settings) }
    }
    Chips {
        Choice("discover.ranking","排行榜",feed==Feed.RANKING){ n.browse(Feed.RANKING) }
        Choice("discover.channel","推荐",feed==Feed.CHANNEL){ n.browse(Feed.CHANNEL) }
        Choice("discover.hot","热歌榜",feed==Feed.HOT){ n.browse(Feed.HOT) }
        Choice("discover.new","新歌速递",feed==Feed.NEW_SONGS){ n.browse(Feed.NEW_SONGS) }
        Choice("discover.categories","分类",feed==Feed.CATEGORY){ n.browse(Feed.CATEGORY) }
        Choice("podcasts.following","关注动态",feed==Feed.FOLLOWING){ n.browse(Feed.FOLLOWING) }
    }
    OnlineList(c,n,true)
}

@Composable
fun Search(c:MusicClient,n:Navigation) {
    val keyboard=LocalSoftwareKeyboardController.current
    fun search(type:Feed) {
        keyboard?.hide()
        n.browse(type,n.query)
    }
    Heading("搜索")
    OutlinedTextField(n.query,{n.query=it},singleLine=true,
        modifier=Modifier.fillMaxWidth().padding(horizontal=T.spacingMedium).testTag("search.query"),
        placeholder={Text("歌曲、歌手或 UP 主")},leadingIcon={Icon(Icons.Rounded.Search,null)},
        shape=RoundedCornerShape(T.radiusLarge),
        keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
        keyboardActions=KeyboardActions(onSearch={search(Feed.VIDEOS)}))
    Chips {
        Choice("search.video","视频",c.page?.feed==Feed.VIDEOS){ search(Feed.VIDEOS) }
        Choice("search.user","UP 主",c.page?.feed==Feed.USERS){ search(Feed.USERS) }
        if(c.library?.searches?.isNotEmpty()==true) {
            Action("search.history",Icons.Rounded.History,"清除搜索历史"){ c.send(Command.ClearSearches) }
            c.library?.searches?.forEach { q ->
                Choice("search.item",q) { n.query=q; search(Feed.VIDEOS) }
            }
        }
    }
    if (c.page?.feed in setOf(Feed.USERS,Feed.VIDEOS,Feed.SPACE,Feed.PARTS)) OnlineList(c,n)
}

@Composable
fun OnlineList(c:MusicClient,n:Navigation,hero:Boolean=false,commentQuery:String?=null) {
    // Ignore the previous track's comments until this panel's results arrive.
    val page = if (commentQuery == null) c.page else c.commentPage?.takeIf { it.query == commentQuery }
    val tracks=page?.tracks.orEmpty()
    val details=page?.details.orEmpty()
    fun loadMore() {
        if (commentQuery == null) c.send(Command.LoadMore)
        else if (page != null) c.send(Command.CommentPage(page.query, true))
    }
    fun retry() {
        if (commentQuery == null) n.browse(page?.feed ?: Feed.RANKING, page?.query.orEmpty())
        else c.send(Command.CommentPage(commentQuery, false))
    }
    if (commentQuery == null) {
        DisposableEffect(c) {
            c.send(Command.CatalogVisibility(true))
            onDispose { c.send(Command.CatalogVisibility(false)) }
        }
    }
    key(commentQuery,page?.feed,page?.query) {
        val list = rememberLazyListState()
        // Only user scrolling can trigger prefetch. A short first page still
        // presents the explicit load button for keyboard and switch users.
        LaunchedEffect(list, tracks.size, details.size, page?.hasMore) {
            if (page?.hasMore != true) return@LaunchedEffect
            snapshotFlow {
                val layout = list.layoutInfo
                val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                list.isScrollInProgress && list.firstVisibleItemIndex > 0 &&
                    last >= layout.totalItemsCount - 3
            }.first { it }
            loadMore()
        }
        LazyColumn(Modifier.fillMaxSize().testTag("catalog.list"),state=list,contentPadding=PaddingValues(bottom=24.dp)){
            if(hero) item {
                val title=when(page?.feed){
                    Feed.HOT -> "热歌榜"
                    Feed.NEW_SONGS -> "新歌速递"
                    Feed.CHANNEL -> "音乐推荐"
                    Feed.FOLLOWING -> "关注动态"
                    Feed.CATEGORY -> page.query.ifEmpty { "探索分类" }
                    Feed.PARTS -> "选集"
                    else -> "音乐排行榜"
                }
                Row(Modifier.padding(T.spacingMedium).fillMaxWidth().clip(RoundedCornerShape(T.radiusExtraLarge))
                    .background(Brush.linearGradient(listOf(Color(0xFF552151),Color(0xFF703CC3),Color(0xFF3A66A8))))
                    .padding(T.spacingLarge),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)) {
                        Text("B I L I   M U S I C",fontSize=10.sp,fontWeight=FontWeight.Bold,color=Color.White.copy(alpha=.85f))
                        Text(title,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Black,color=Color.White)
                        if(tracks.isNotEmpty()) FilledTonalButton({ c.send(Command.PlayAll(tracks,0)) },
                            Modifier.padding(top=12.dp).testTag("playback.all")) {
                            Icon(Icons.Rounded.PlayArrow,null); Text("播放全部")
                        }
                    }
                    Artwork(tracks.firstOrNull()?.coverUrl.orEmpty(),90.dp)
                }
            }
            if(page!=null && page.feed in setOf(Feed.FOLDERS, Feed.FOLDER_TRACKS, Feed.HISTORY)) item {
                Chips {
                    if(page.feed==Feed.FOLDER_TRACKS) {
                        Choice("folder.back","返回收藏夹"){n.browse(Feed.FOLDERS)}
                        if(tracks.isNotEmpty()){
                            Choice("playback.folder","播放全部"){c.send(Command.PlayFolder(page.query))}
                            Choice("folder.import.pick","导入到歌单"){n.importFolder=page.query}
                        }
                    }
                    Action("library.refresh",Icons.Rounded.Refresh,"刷新列表"){c.send(Command.RefreshCatalog)}
                }
            }
            if(!hero && page?.feed==Feed.PARTS && tracks.isNotEmpty()) item {
                Chips {Choice("playback.all","播放全部分 P"){c.send(Command.PlayAll(tracks,0))}}
            }
            items(details,key={ "detail"+it.id }) { item ->
                val tag=when(page?.feed){
                    Feed.USERS -> "search.space"
                    Feed.FOLDERS -> if(n.folderTrack!=null) "library.folder.add" else "library.folder"
                    Feed.CATEGORY -> "category.select"
                    else -> "comment.body"
                }
                ListItem(
                    leadingContent={ if(item.image.isNotEmpty()) Artwork(item.image,40.dp) },
                    headlineContent={Text(item.title,fontWeight=FontWeight.SemiBold)},
                    supportingContent={if(item.subtitle.isNotEmpty())Text(item.subtitle)},
                    modifier=Modifier.testTag(tag).clickable(enabled=page?.feed!=Feed.COMMENTS) {
                        when(page?.feed){
                            Feed.USERS -> n.browse(Feed.SPACE,item.id)
                            Feed.FOLDERS -> {
                                val t=n.folderTrack
                                if(t==null) n.browse(Feed.FOLDER_TRACKS,item.id)
                                else { c.send(Command.AddToFolder(item.id,t)); n.folderTrack=null }
                            }
                            Feed.CATEGORY -> n.browse(Feed.CATEGORY,item.id)
                            else -> Unit
                        }
                    }
                )
            }
            items(tracks,key={it.id}) { TrackRow(c,n,it) }
            if((commentQuery == null || page != null) && tracks.isEmpty() && details.isEmpty() && c.pending.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Icon(Icons.Rounded.Headphones,null,Modifier.size(44.dp),tint=T.colorPrimary)
                    Text("暂无内容",Modifier.padding(10.dp),style=MaterialTheme.typography.titleMedium)
                    TextButton({retry()},Modifier.testTag("catalog.retry")){Text("重新加载")}
                }
            }
            if(page?.hasMore==true) item {
                TextButton({loadMore()},Modifier.fillMaxWidth().testTag("search.more"),enabled=c.pending.isEmpty()){Text("加载更多")}
            }
        }
    }
}

@Composable
fun TrackRow(c:MusicClient,n:Navigation,t:Track,selected:Boolean?=null,toggle:()->Unit={}) {
    var menu by remember(t.id){ mutableStateOf(false) }
    val liked=c.library?.favorites?.any{it.id==t.id}==true
    Row(Modifier.fillMaxWidth().testTag("playback.play").clickable{
        if(selected==null)c.send(Command.Play(t)) else toggle()
    }.padding(start=T.spacingMedium,end=4.dp,top=7.dp,bottom=7.dp),verticalAlignment=Alignment.CenterVertically) {
        if(selected!=null) Checkbox(selected,{toggle()})
        Artwork(t.coverUrl)
        Caption(t.title,t.artist,Modifier.weight(1f))
        if(c.player?.current?.track?.id==t.id) Icon(Icons.Rounded.GraphicEq,"当前曲目",tint=MaterialTheme.colorScheme.primary)
        Action("library.favorite",if(liked)Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,if(liked)"取消喜欢" else "喜欢",liked){c.send(Command.Favorite(t))}
        Box {
            Action("track.more",Icons.Rounded.MoreHoriz,"更多操作"){menu=true}
            DropdownMenu(menu,{menu=false}) {
                @Composable fun entry(id:String,label:String,action:()->Unit) {
                    DropdownMenuItem(text={Text(label)},modifier=Modifier.testTag(id),onClick={menu=false; action()})
                }
                entry("playback.queue.next","下一首播放"){ c.send(Command.PlayNext(t)) }
                entry("playback.queue.add","加到队列"){ c.send(Command.Enqueue(t)) }
                entry("playlist.pick","加到歌单"){ n.add=t }
                entry("download.start","下载"){ c.send(Command.DownloadTrack(t)) }
                entry("playback.parts","视频选集"){ n.select(Tab.Discover); n.browse(Feed.PARTS,t.bvid) }
                entry("playback.comments","查看评论"){ n.comments(t) }
                entry("folder.pick","加入 B 站收藏夹"){ n.select(Tab.Library); n.shelf=Shelf.Online; n.folderTrack=t; n.browse(Feed.FOLDERS) }
            }
        }
    }
}
