package music.bili.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import music.bili.core.*
import music.bili.core.Command
import music.bili.app.AndroidTheme as T

fun time(ms:Long):String = "%d:%02d".format(ms/60000,ms/1000%60)

@Composable
private fun PlayButton(c:MusicClient,p:PlaybackState,large:Boolean) {
    val play=!p.wantsPlay
    FilledIconButton({c.send(if(play)Command.Resume else Command.Pause)},
        Modifier.size(if(large)64.dp else 48.dp).testTag(if(play)"playback.resume" else "playback.pause")) {
        Icon(if(play)Icons.Rounded.PlayArrow else Icons.Rounded.Pause,if(play)"播放" else "暂停",Modifier.size(if(large)40.dp else 28.dp))
    }
}

@Composable
fun MiniPlayer(c:MusicClient,n:Navigation) {
    val p=c.player ?: return
    val t=p.current?.track
    Surface(tonalElevation=3.dp,modifier=Modifier.fillMaxWidth().testTag("playback.restore")){
        Column {
            MiniTimeline(c)
            Row(Modifier.padding(start=12.dp,end=4.dp,top=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.weight(1f).testTag("playback.expanded").clickable{n.panel=Panel.Player},verticalAlignment=Alignment.CenterVertically){
                    Artwork(t?.coverUrl.orEmpty(),46.dp)
                    Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                        Text(t?.title ?: "未在播放",Modifier.testTag("player.title"),fontWeight=FontWeight.SemiBold,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                        val artist = t?.artist.orEmpty()
                        val link = if (artist.isNotBlank()) Modifier.testTag("playback.mini.artist")
                            .clickable(onClickLabel="查找 UP 主"){ n.artist(artist) } else Modifier
                        Text(if(t==null)"选择一首歌曲" else artist,link.padding(vertical=3.dp),
                            color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
                PlayButton(c,p,false)
                Action("playback.next",Icons.Rounded.SkipNext,"下一首"){c.send(Command.Next)}
                Action("queue.open",Icons.AutoMirrored.Rounded.QueueMusic,"队列"){n.panel=Panel.Queue}
            }
        }
    }
}

@Composable
fun Expanded(c:MusicClient,n:Navigation) {
    val p=c.player ?: return
    val reading = n.reading
    val t=p.current?.track
    Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth()) {
        Action("panel.close",Icons.Rounded.KeyboardArrowDown,"收起"){n.panel=null}
        Spacer(Modifier.weight(1f))
        Action("lyrics.display",Icons.Rounded.Lyrics,"歌词",reading){
            n.reading=!reading
            if(!reading && c.lyrics?.status==LyricsStatus.EMPTY) c.send(Command.RetryLyrics)
        }
        Action("lyrics.tools",Icons.Rounded.Tune,"歌词匹配"){n.panel=Panel.Lyrics}
        Action("queue.open",Icons.AutoMirrored.Rounded.QueueMusic,"队列"){n.panel=Panel.Queue}
        if(t!=null) Action("playback.comments",Icons.AutoMirrored.Rounded.Comment,"评论"){n.comments(t)}
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(
        listOf(T.colorPrimary.copy(alpha=.14f),T.colorSecondary.copy(alpha=.07f),Color.Transparent)))) {
        val split=maxWidth>=T.layoutCompact || (maxWidth>maxHeight && maxWidth>=560.dp)
        val artSize=minOf(T.layoutArtwork,if(split)maxWidth*.34f else maxWidth*.75f,maxOf(112.dp,maxHeight-290.dp))
        Row(Modifier.fillMaxSize().padding(horizontal=T.spacingMedium),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical=T.spacingMedium),
                horizontalAlignment=Alignment.CenterHorizontally) {
                if(reading && !split) LyricsView(c,Modifier.height(artSize))
                else Artwork(t?.coverUrl.orEmpty(),artSize)
                Spacer(Modifier.height(T.spacingLarge))
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).testTag("player.title")) {
                        Text(t?.title ?: "未在播放", style=MaterialTheme.typography.titleLarge, maxLines=2,
                            overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        if(t!=null && t.artist.isNotBlank()) Text(t.artist, modifier=Modifier.testTag("playback.artist")
                            .clickable{n.artist(t.artist)}
                            .padding(vertical=8.dp),maxLines=1, color=MaterialTheme.colorScheme.primary)
                        t?.albumTitle?.takeIf{it.isNotBlank()}?.let{ Text(it,style=MaterialTheme.typography.labelMedium,maxLines=1) }
                    }
                    if(t!=null){
                        val liked=c.library?.favorites?.any{it.id==t.id}==true
                        Action("library.favorite",if(liked)Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,"喜欢",liked){c.send(Command.Favorite(t))}
                        Action("playlist.pick",Icons.Rounded.Add,"加入歌单"){n.add=t}
                    }
                }
                Timeline(c)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
                    Action("playback.shuffle",Icons.Rounded.Shuffle,if(p.shuffled)"关闭随机" else "随机播放",p.shuffled){c.send(Command.ToggleShuffle)}
                    Action("playback.previous",Icons.Rounded.SkipPrevious,"上一首"){c.send(Command.Previous)}
                    PlayButton(c,p,true)
                    Action("playback.next",Icons.Rounded.SkipNext,"下一首"){c.send(Command.Next)}
                    Action("playback.repeat",if(p.repeatMode==RepeatMode.ONE)Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        when(p.repeatMode){RepeatMode.ALL -> "列表循环";RepeatMode.ONE -> "单曲循环";else -> "顺序播放"},p.repeatMode!=RepeatMode.NONE){c.send(Command.CycleRepeat)}
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Action("playback.mute",if(p.muted)Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeDown,
                        if(p.muted)"取消静音" else "静音",p.muted){c.send(Command.ToggleMute)}
                    var volume by remember{mutableStateOf<Float?>(null)}
                    Slider(volume ?: p.volume.toFloat(),{volume=it},modifier=Modifier.weight(1f).testTag("playback.volume"),
                        onValueChangeFinished={volume?.let{c.send(Command.SetVolume(it.toDouble()))};volume=null})
                    Text(((volume ?: p.volume.toFloat())*100).toInt().toString()+"%",Modifier.testTag("volume.value"))
                }
                when(p.phase){
                    Phase.LOADING,Phase.BUFFERING -> Text("正在缓冲…",Modifier.testTag("player.buffering"))
                    Phase.FAILED -> Text("无法播放，请重试",Modifier.testTag("player.failed"))
                    Phase.PLAYING -> Text("正在播放",Modifier.testTag("player.playing"),style=MaterialTheme.typography.labelSmall)
                    else -> Unit
                }
            }
            if(split && (c.settings?.showLyrics!=false || reading)) LyricsView(c,Modifier.weight(1f).fillMaxHeight())
        }
    }
}

// Display-only. An actual sample, pause, seek or instance change always
// supersedes the estimate. No frame callbacks reach the Rust boundary.
@Composable
private fun displayPosition(c:MusicClient): State<Float> {
    val actual=c.position.toFloat()
    val phase=c.player?.phase
    val value=remember(c.player?.instance){Animatable(actual)}
    LaunchedEffect(actual,phase,c.duration) {
        value.snapTo(actual)
        if(phase==Phase.PLAYING && c.duration>c.position) {
            value.animateTo(minOf(actual+250f,c.duration.toFloat()),tween(250,easing=LinearEasing))
        }
    }
    return value.asState()
}
@Composable
private fun MiniTimeline(c:MusicClient) {
    val displayed=displayPosition(c)
    LinearProgressIndicator(progress={if(c.duration>0)displayed.value/c.duration else 0f},
        modifier=Modifier.fillMaxWidth().height(2.dp))
}

@Composable
private fun Timeline(c:MusicClient) {
    var preview by remember(c.player?.instance){mutableStateOf<Float?>(null)}
    val duration=c.duration.coerceAtLeast(1)
    val value=(preview ?: displayPosition(c).value).coerceIn(0f,duration.toFloat())
    Slider(value,{preview=it},modifier=Modifier.testTag("playback.seek"),valueRange=0f..duration.toFloat(),
        onValueChangeFinished={preview?.let{c.send(Command.Seek(it.toLong()))};preview=null})
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text(time(value.toLong()),style=MaterialTheme.typography.labelSmall,modifier=Modifier.testTag("player.position"))
        Text("-"+time(duration-value.toLong()),style=MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun LyricsView(c:MusicClient,modifier:Modifier) {
    val l=c.lyrics ?: return
    val list=rememberLazyListState()
    val active=c.line
    val touching by list.interactionSource.collectIsDraggedAsState()
    var manual by remember(l.trackId){ mutableStateOf(false) }
    LaunchedEffect(touching){if(touching)manual=true}
    LaunchedEffect(active,manual,l.trackId){
        if(!manual && active!=null && active in l.lines.indices) list.animateScrollToItem(active)
    }
    BoxWithConstraints(modifier.testTag("lyrics.lines")){
        if(l.lines.isEmpty()) Text(when(l.status){
            LyricsStatus.LOADING -> "正在匹配歌词…"
            LyricsStatus.INSTRUMENTAL -> "纯音乐"
            else -> "暂无歌词，点右上角调整匹配"
        },modifier=Modifier.align(Alignment.Center))
        val fade = remember { Brush.verticalGradient(0f to Color.Transparent,.14f to Color.Black,
            .86f to Color.Black,1f to Color.Transparent) }
        LazyColumn(modifier=Modifier.fillMaxSize().graphicsLayer { compositingStrategy=CompositingStrategy.Offscreen }
                .drawWithContent { drawContent();drawRect(fade,blendMode=BlendMode.DstIn) },
            state=list,contentPadding=PaddingValues(vertical=maxHeight*.38f),verticalArrangement=Arrangement.spacedBy(T.lyricsLineSpacing)) {
            itemsIndexed(l.lines){i,line->
                val highlight=i==active
                val tint by animateColorAsState(if(highlight)MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha=.66f),label="line")
                Text(line.text,Modifier.fillMaxWidth().testTag("lyrics.seek").semantics { selected=highlight }.clickable(enabled=l.synced){manual=false;c.send(Command.SeekLine(i))}.padding(horizontal=12.dp),
                    fontSize=if(highlight)T.lyricsActiveFontSize else T.lyricsNormalFontSize,fontWeight=if(highlight)FontWeight.Bold else FontWeight.Normal,color=tint)
            }
        }
        if(manual) FilledTonalButton({manual=false},modifier=Modifier.align(Alignment.BottomEnd)){Text("跟随播放")}
    }
}

@Composable
fun LyricsPanel(c:MusicClient,n:Navigation) {
    PanelTitle("歌词匹配",n)
    var query by remember{mutableStateOf(c.player?.current?.track?.title.orEmpty())}
    var input by remember{mutableStateOf("")}
    val keyboard=LocalSoftwareKeyboardController.current
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=T.spacingMedium).testTag("lyrics.editor")) {
        item {
            Row(verticalAlignment=Alignment.CenterVertically){
                Action("lyrics.slower",Icons.Rounded.Remove,"延后半秒"){c.send(Command.SetOffset(c.offset-500))}
                Text(c.offset.toString()+" ms",Modifier.testTag("lyrics.offset.value"))
                Action("lyrics.offset",Icons.Rounded.Add,"提前半秒"){c.send(Command.SetOffset(c.offset+500))}
                TextButton({c.send(Command.SetOffset(0))},Modifier.testTag("lyrics.reset")){Text("重置")}
            }
            OutlinedTextField(query,{query=it},Modifier.fillMaxWidth().testTag("lyrics.query"),singleLine=true,label={Text("歌名或歌手")})
            Chips {
                Choice("lyrics.search","搜索"){keyboard?.hide(); c.send(Command.SearchLyrics(query))}
                Choice("lyrics.subtitle","字幕语言"){c.send(Command.Subtitles)}
                Choice("lyrics.retry","重新匹配"){c.send(Command.RetryLyrics); n.reading=true; n.panel=Panel.Player}
            }
        }
        items(c.candidates) { candidate ->
            ListItem(headlineContent={Text(candidate.title)},supportingContent={Text(candidate.artist+"  "+candidate.album)},
                modifier=Modifier.testTag("lyrics.select").clickable{c.send(Command.SelectLyrics(candidate.id)); n.reading=true; n.panel=Panel.Player})
        }
        item {
            OutlinedTextField(input,{input=it},Modifier.fillMaxWidth().testTag("lyrics.text"),minLines=3,maxLines=8,label={Text("粘贴 LRC 或纯文本")})
            Button({ c.send(Command.ImportLyrics(input)); n.reading=true; n.panel=Panel.Player },Modifier.testTag("lyrics.import"),enabled=input.isNotBlank()){Text("使用这份歌词")}
        }
    }
}

@Composable
fun QueueView(c:MusicClient,n:Navigation) {
    PanelTitle("播放队列 · "+c.queue.size,n)
    val selected=remember{mutableStateListOf<Long>()}
    var edit by remember{mutableStateOf(false)}
    Chips {
        Choice("queue.edit",if(edit)"完成" else "批量选择"){ edit=!edit;selected.clear() }
        if(selected.isNotEmpty()) Choice("queue.remove.selected","移除所选"){c.send(Command.RemoveItems(selected.toList()));selected.clear()}
        Choice("playback.queue.clear","清空队列"){n.confirm("清空队列并停止播放？"){c.send(Command.ClearQueue)}}
    }
    LazyColumn(Modifier.fillMaxSize().testTag("queue.list")){
        if(c.queue.isEmpty()) item{Empty("队列为空")}
        itemsIndexed(c.queue,key={_,i->i.key}){index,item->
            Row(Modifier.fillMaxWidth().padding(start=8.dp),verticalAlignment=Alignment.CenterVertically) {
                val key=item.key
                val t=item.track
                val checked = key in selected
                val target = Modifier.weight(1f).testTag("playback.queue.select")
                val interaction = if (edit) {
                    target.toggleable(value = checked, role = Role.Checkbox) { choose ->
                        if (choose) selected.add(key) else selected.remove(key)
                    }
                } else target.clickable { c.send(Command.SelectItem(key)) }
                Row(interaction.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (edit) Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
                    if (c.player?.current?.key == key) {
                        Icon(Icons.Rounded.GraphicEq, "正在播放", tint = MaterialTheme.colorScheme.primary)
                    }
                    Caption(t.title, t.artist, Modifier.weight(1f))
                }
                if(index>0) Action("playback.queue.move",Icons.Rounded.ArrowUpward,"上移"){c.send(Command.MoveItem(key,index-1))}
                Action("playlist.pick",Icons.Rounded.Add,"加入歌单"){n.add=t}
                Action("playback.queue.remove",Icons.Rounded.Close,"移除"){c.send(Command.RemoveItems(listOf(key)))}
            }
        }
    }
}
