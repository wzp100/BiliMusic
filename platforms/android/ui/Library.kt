package music.bili.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import music.bili.core.*
import music.bili.core.Command
import music.bili.app.AndroidTheme as T

private val onlineLibraryFeeds = setOf(Feed.FOLDERS, Feed.FOLDER_TRACKS, Feed.HISTORY)

@Composable
fun LibraryView(c:MusicClient,n:Navigation) {
    val lib=c.library ?: return
    val selected=lib.playlists.find { it.id==n.playlistId }
    if(selected!=null) {
        key(selected.id) { PlaylistView(c,n,selected) }
        return
    }
    // Discovery and search can replace the online page while this tab is hidden.
    val shelf = if (n.shelf == Shelf.Online && c.page?.feed !in onlineLibraryFeeds) Shelf.Playlists else n.shelf
    Row(verticalAlignment=Alignment.CenterVertically){
        Heading("资料库")
        Spacer(Modifier.weight(1f))
        Action("library.playlist.create",Icons.Rounded.Add,"新建歌单"){ n.creating=true }
    }
    Chips {
        Choice("library.playlists","歌单",shelf==Shelf.Playlists){ n.shelf=Shelf.Playlists }
        Choice("library.favorites","我喜欢",shelf==Shelf.Favorites){ n.shelf=Shelf.Favorites }
        Choice("library.recents","最近播放",shelf==Shelf.Recent){ n.shelf=Shelf.Recent }
        Choice("library.downloads","下载",shelf==Shelf.Downloads){ n.shelf=Shelf.Downloads }
        Choice("library.folders","B 站收藏夹",shelf==Shelf.Online && c.page?.feed==Feed.FOLDERS){
            n.shelf=Shelf.Online; n.folderTrack=null; n.browse(Feed.FOLDERS)
        }
        Choice("library.history","历史记录",shelf==Shelf.Online && c.page?.feed==Feed.HISTORY){
            n.shelf=Shelf.Online; n.browse(Feed.HISTORY)
        }
    }
    if(shelf==Shelf.Online){ OnlineList(c,n); return }
    key(shelf) {
        LazyColumn(Modifier.fillMaxSize().testTag("library.list")){
            when(shelf) {
                Shelf.Playlists -> {
                    if(lib.playlists.isEmpty()) item{ Empty("还没有本地歌单，点 + 新建") }
                    items(lib.playlists,key={it.id}) { p ->
                        Row(Modifier.fillMaxWidth().testTag("playlist.open").clickable{n.playlistId=p.id}
                            .padding(T.spacingMedium),verticalAlignment=Alignment.CenterVertically){
                            Artwork(p.coverUrl,70.dp)
                            Caption(p.name,p.tracks.size.toString()+" 首  "+p.description,Modifier.weight(1f))
                            Icon(Icons.Rounded.ChevronRight,null)
                        }
                    }
                }
                Shelf.Downloads -> {
                    if(c.downloads.isEmpty())item{Empty("还没有下载")}
                    else item {
                        Chips { Choice("download.clear","清空下载") {
                            n.confirm("停止下载并清除本应用下载的文件和记录？旧版原文件会保留。"){ c.send(Command.ClearDownloads) }
                        } }
                    }
                    items(c.downloads,key={it.track.id}) { d ->
                        val status = when(d.status){
                                Transfer.COMPLETE -> "已下载 · %.1f MB".format(d.fileSize/1048576.0)
                                Transfer.CANCELLED -> "已取消"
                                Transfer.FAILED -> "下载失败"
                                else -> ((c.progress[d.track.id] ?: 0.0)*100).toInt().toString()+"%"
                            }
                        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                            Row(Modifier.weight(1f).testTag("download.play").clickable { c.send(Command.Play(d.track)) },verticalAlignment=Alignment.CenterVertically) {
                                Artwork(d.track.coverUrl)
                                Caption(d.track.title,status,Modifier.weight(1f))
                            }
                            if(d.status==Transfer.DOWNLOADING || d.status==Transfer.QUEUED)
                                Action("download.cancel",Icons.Rounded.Close,"取消下载"){c.send(Command.CancelDownload(d.track.id))}
                            if(d.status==Transfer.CANCELLED||d.status==Transfer.FAILED)
                                Action("download.retry",Icons.Rounded.Refresh,"重试下载"){c.send(Command.RetryDownload(d.track.id))}
                            Action("download.delete",Icons.Rounded.Delete,"删除下载"){
                                n.confirm("删除下载文件？"){ c.send(Command.DeleteDownload(d.track.id)) }
                            }
                        }
                    }
                }
                Shelf.Favorites,Shelf.Recent -> {
                    val tracks=if(shelf==Shelf.Favorites)lib.favorites else lib.recent
                    if(tracks.isEmpty()) item{ Empty("暂无歌曲") }
                    else item {
                        Chips {
                            Choice("playback.all","播放全部"){c.send(Command.PlayAll(tracks,0))}
                            if(shelf==Shelf.Recent) Choice("library.recent","清空记录"){n.confirm("清空最近播放？"){ c.send(Command.ClearRecent) }}
                        }
                    }
                    items(tracks,key={it.id}){TrackRow(c,n,it)}
                }
                else -> Unit
            }
        }
    }
}

@Composable
fun Empty(text:String) {
    Text(text,Modifier.padding(T.spacingLarge),color=MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PlaylistView(c:MusicClient,n:Navigation,p:Playlist) {
    var choosing by remember{mutableStateOf(false)}
    val chosen=remember{mutableStateListOf<String>()}
    Row(verticalAlignment=Alignment.CenterVertically) {
        Action("playlist.back",Icons.AutoMirrored.Rounded.ArrowBack,"返回"){n.playlistId=null}
        Caption(p.name,p.description.ifEmpty{p.tracks.size.toString()+" 首"},Modifier.weight(1f).testTag("playlist.title"))
        Action("library.playlist.edit",Icons.Rounded.Edit,"编辑歌单"){n.editing=p}
        Action("library.playlist.delete",Icons.Rounded.Delete,"删除歌单"){
            n.confirm("删除歌单「"+p.name+"」？"){c.send(Command.DeletePlaylist(p.id)); n.playlistId=null}
        }
    }
    if(p.tracks.isEmpty()) { Empty("歌单是空的"); return }
    Chips {
        Choice("playback.all","播放全部"){c.send(Command.PlayAll(p.tracks,0))}
        Choice("playlist.select",if(choosing)"完成" else "选择歌曲"){choosing=!choosing;chosen.clear()}
        if(chosen.isNotEmpty()) Choice("library.playlist.remove","移除 ("+chosen.size+")"){
            c.send(Command.RemoveTracks(p.id,chosen.toList()));chosen.clear();choosing=false
        }
    }
    LazyColumn(Modifier.testTag("playlist.list")) {
        itemsIndexed(p.tracks) { _,t ->
            TrackRow(c,n,t,if(choosing)t.id in chosen else null){if(!chosen.remove(t.id))chosen.add(t.id)}
        }
    }
}

@Composable
fun Dialogs(c:MusicClient,n:Navigation) {
    if(n.creating || n.editing!=null) return
    n.prompt?.let { (title,action) ->
        AlertDialog(onDismissRequest={n.prompt=null},title={Text(title)},
            confirmButton={ TextButton({n.prompt=null;action()},Modifier.testTag("confirm")){Text("确定")} },
            dismissButton={ TextButton({n.prompt=null}){Text("取消")} })
    }
    n.importFolder?.let { folder ->
        AlertDialog(onDismissRequest={n.importFolder=null},title={Text("导入收藏夹到歌单")},
            text={ LazyColumn { items(c.library?.playlists.orEmpty()) { p ->
                TextButton({
                    c.send(Command.ImportFolder(folder,p.id))
                    n.importFolder=null
                },Modifier.fillMaxWidth().testTag("library.folder.import")){ Text(p.name) }
            } } },
            confirmButton={TextButton({n.creating=true}){Text("新建歌单")}},
            dismissButton={TextButton({n.importFolder=null}){Text("取消")}})
    }
    n.add?.let { song ->
        AlertDialog(onDismissRequest={n.add=null},title={Text("添加到歌单",fontWeight=FontWeight.Bold)},
            text={ LazyColumn {
                items(c.library?.playlists.orEmpty()) { p ->
                    TextButton({
                        c.send(Command.AddTracks(p.id,listOf(song))); n.add=null
                    }, Modifier.fillMaxWidth().testTag("library.playlist.add")){Text(p.name)}
                }
            }},
            confirmButton={ TextButton({n.creating=true},Modifier.testTag("playlist.new")){ Text("新建歌单") } },
            dismissButton={ TextButton({n.add=null}){ Text("关闭") } })
    }
}

@Composable
fun PlaylistEditor(c: MusicClient, n: Navigation) {
    val old = n.editing
    var name by remember(old?.id) { mutableStateOf(old?.name.orEmpty()) }
    var notes by remember(old?.id) { mutableStateOf(old?.description.orEmpty()) }
    fun close() {
        n.creating = false
        n.editing = null
    }
    androidx.activity.compose.BackHandler { close() }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().widthIn(max = 620.dp)
                .verticalScroll(rememberScrollState()).padding(T.spacingMedium),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Action("playlist.cancel", Icons.AutoMirrored.Rounded.ArrowBack, "返回") { close() }
                Heading(if (old == null) "新建歌单" else "编辑歌单")
            }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().testTag("playlist.name"),
                label = { Text("歌单名称") }, singleLine = true)
            OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth().testTag("playlist.description"),
                label = { Text("描述") }, minLines = 2, maxLines = 4)
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton({ close() }) { Text("取消") }
                Button({
                    c.send(if (old == null) Command.CreatePlaylist(name, notes) else Command.EditPlaylist(old.id, name, notes))
                    close()
                }, Modifier.testTag("playlist.save"), enabled = name.isNotBlank()) { Text("保存") }
            }
        }
    }
}
