import SwiftUI

struct LibraryView: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    private var shelf: Shelf {
        guard nav.shelf == .online else { return nav.shelf }
        switch client.page?.feed {
        case .folders, .folderTracks, .history: return .online
        default: return .playlists
        }
    }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Palette.spacingMedium) {
                if let value = client.library?.playlists.first(where: { $0.id == nav.playlistID }) {
                    PlaylistContents(playlist: value).id(value.id)
                } else {
                    HStack {
                        Heading("资料库")
                        IconAction("library.playlist.create", "plus.circle.fill", "新建歌单", active: true) {
                            nav.sheet = .playlist(nil)
                        }
                    }
                    Chips {
                        Pill("library.playlists", "歌单", shelf == .playlists) { nav.shelf = .playlists }
                        Pill("library.favorites", "我喜欢", shelf == .favorites) { nav.shelf = .favorites }
                        Pill("library.recents", "最近播放", shelf == .recent) { nav.shelf = .recent }
                        Pill("library.downloads", "下载", shelf == .downloads) { nav.shelf = .downloads }
                        Pill("library.folders", "B 站收藏夹", shelf == .online && client.page?.feed == .folders) {
                            online(.folders)
                        }
                        Pill("library.history", "历史记录", shelf == .online && client.page?.feed == .history) {
                            online(.history)
                        }
                    }
                    switch shelf {
                    case .playlists: playlists
                    case .favorites: songs(client.library?.favorites ?? [])
                    case .recent: songs(client.library?.recent ?? [])
                    case .online: Results(hero: false)
                    case .downloads:
                        if client.downloads.isEmpty { Text("还没有下载").foregroundStyle(.secondary) }
                        else {
                            Pill("download.clear", "清空下载") {
                                nav.confirm("停止下载并清除本应用下载的文件和记录？旧版原文件会保留。") {
                                    client.send(.clearDownloads)
                                }
                            }
                        }
                        LazyVStack(spacing: 14) {
                            ForEach(client.downloads, id: \.track.id) { item in DownloadRow(item: item) }
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(Palette.spacingMedium)
        }
    }

    private func online(_ feed: Feed) {
        nav.folderTrack = nil
        nav.shelf = .online
        client.send(.browse(feed: feed, query: ""))
    }
    private var empty: some View {
        ContentUnavailableView("暂无内容", systemImage: "music.note.list",
                               description: Text("可从歌曲菜单添加音乐"))
    }
    @ViewBuilder private var playlists: some View {
        let values = client.library?.playlists ?? []
        if values.isEmpty { empty }
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 252), spacing: 16)], spacing: 16) {
            ForEach(values, id: \.id) { item in
                Button { nav.playlistID = item.id } label: {
                    HStack(spacing: 14) {
                        Cover(url: item.coverUrl.isEmpty ? item.tracks.first?.coverUrl ?? "" : item.coverUrl, edge: 72)
                        Caption(title: item.name, detail: "\(item.tracks.count) 首 · \(item.description)")
                        Image(systemName: "chevron.forward").foregroundStyle(.secondary)
                    }.padding(12).background(.thinMaterial, in: RoundedRectangle(cornerRadius: Palette.radiusLarge))
                }.buttonStyle(.plain).accessibilityIdentifier("playlist.open")
            }
        }
    }
    @ViewBuilder private func songs(_ values: [Track]) -> some View {
        if values.isEmpty {
            empty
        } else {
            Chips {
                PlayAll(tracks: values)
                if shelf == .recent {
                    Pill("library.recent", "清空记录") {
                        nav.confirm("清空最近播放？") { client.send(.clearRecent) }
                    }
                }
            }
            LazyVStack { ForEach(values, id: \.id) { track in SongRow(track: track) } }
        }
    }
}

struct DownloadRow: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    let item: Download
    var body: some View {
        let track = item.track
        HStack {
            Button { client.send(.play(track: track)) } label: {
                HStack {
                    Cover(url: track.coverUrl)
                    VStack(alignment: .leading, spacing: 4) {
                        Caption(title: track.title, detail: subtitle)
                        if item.status == .downloading {
                            ProgressView(value: client.progress[track.id] ?? item.progress)
                        }
                    }
                }.contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityIdentifier("download.play").accessibilityValue(subtitle)
            switch item.status {
            case .downloading, .queued:
                IconAction("download.cancel", "xmark.circle", "取消下载") { client.send(.cancelDownload(id: track.id)) }
            case .failed, .cancelled:
                IconAction("download.retry", "arrow.clockwise", "重试下载") { client.send(.retryDownload(id: track.id)) }
            case .complete: EmptyView()
            }
            IconAction("download.delete", "trash", "删除下载") {
                nav.confirm("删除下载文件？") { client.send(.deleteDownload(id: track.id)) }
            }
        }
    }
    private var subtitle: String {
        switch item.status {
        case .complete: "已下载 · " + ByteCountFormatter.string(fromByteCount: item.fileSize, countStyle: .file)
        case .queued: "等待下载"
        case .downloading: "正在下载"
        case .cancelled: "已取消"
        case .failed: "下载失败或文件丢失"
        }
    }
}

struct PlaylistContents: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    let playlist: Playlist
    @State private var selecting = false
    @State private var chosen: Set<String> = []
    var body: some View {
        HStack(spacing: 4) {
            IconAction("playlist.back", "chevron.backward", "返回") { nav.playlistID = nil }
            Caption(title: playlist.name, detail: playlist.description.isEmpty ? "\(playlist.tracks.count) 首" : playlist.description)
                .accessibilityIdentifier("playlist.title")
            IconAction("library.playlist.edit", "pencil", "编辑歌单") { nav.sheet = .playlist(playlist) }
            IconAction("library.playlist.delete", "trash", "删除歌单") {
                nav.confirm("删除歌单「\(playlist.name)」？") {
                    client.send(.deletePlaylist(id: playlist.id))
                    nav.playlistID = nil
                }
            }
        }
        Chips {
            PlayAll(tracks: playlist.tracks)
            Pill("playlist.select", selecting ? "完成" : "选择歌曲") {
                selecting.toggle()
                chosen.removeAll()
            }
            if !chosen.isEmpty {
                Pill("library.playlist.remove", "移除 (\(chosen.count))") {
                    client.send(.removeTracks(id: playlist.id, ids: Array(chosen)))
                    chosen.removeAll()
                    selecting = false
                }
            }
        }
        LazyVStack {
            ForEach(playlist.tracks, id: \.id) { track in
                if selecting {
                    SongRow(track: track, selected: chosen.contains(track.id)) {
                        if !chosen.insert(track.id).inserted { chosen.remove(track.id) }
                    }
                } else { SongRow(track: track) }
            }
        }
    }
}

struct PlaylistEditor: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    let old: Playlist?
    @State private var name = ""
    @State private var notes = ""
    var body: some View {
        VStack(spacing: 20) {
            Heading(old == nil ? "新建歌单" : "编辑歌单")
            FormField(id: "playlist.name", title: "歌单名称", text: $name)
            FormField(id: "playlist.description", title: "描述", text: $notes)
            HStack {
                Spacer()
                Button("取消") { nav.sheet = nil }.keyboardShortcut(.cancelAction)
                Button("保存") {
                    if let old { client.send(.editPlaylist(id: old.id, name: name, description: notes)) }
                    else { client.send(.createPlaylist(name: name, description: notes)) }
                    nav.sheet = nil
                }
                .buttonStyle(.borderedProminent).disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("playlist.save")
            }
        }
        .onAppear { name = old?.name ?? ""; notes = old?.description ?? "" }
    }
}

struct TargetPlaylist: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    var track: Track?
    var folder: String?
    var body: some View {
        VStack {
            HStack {
                Heading(folder == nil ? "加入歌单" : "导入收藏夹到歌单")
                IconAction("sheet.close", "xmark", "关闭") { nav.sheet = nil }
            }
            ScrollView {
                ForEach(client.library?.playlists ?? [], id: \.id) { item in
                    Button {
                        if let folder { client.send(.importFolder(folder: folder, playlist: item.id)) }
                        if let track { client.send(.addTracks(id: item.id, tracks: [track])) }
                        nav.sheet = nil
                    } label: {
                        Text(item.name).frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
                    }.buttonStyle(.plain).accessibilityIdentifier(folder == nil ? "library.playlist.add" : "library.folder.import")
                }
            }
            Pill("playlist.new", "新建歌单") { nav.sheet = .playlist(nil) }
        }
    }
}
