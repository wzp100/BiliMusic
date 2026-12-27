import SwiftUI

struct Discovery: View {
    @Environment(MusicClient.self) var client
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Palette.spacingMedium) {
                HStack {
                    Heading("发现")
                    IconAction("discover.refresh", "arrow.clockwise", "刷新") { client.send(.refreshCatalog) }
                }
                Chips {
                    filter("discover.ranking", "排行榜", .ranking)
                    filter("discover.channel", "推荐", .channel)
                    filter("discover.hot", "热歌榜", .hot)
                    filter("discover.new", "新歌速递", .newSongs)
                    filter("discover.categories", "分类", .category)
                    filter("podcasts.following", "关注动态", .following)
                }
                Results(hero: true)
            }
            .padding(Palette.spacingMedium)
        }
    }
    private func filter(_ tag: String, _ label: String, _ feed: Feed) -> some View {
        Pill(tag, label, client.page?.feed == feed) { client.send(.browse(feed: feed, query: "")) }
    }
}

struct FindMusic: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    @FocusState private var focused: Bool
    var body: some View {
        @Bindable var nav = nav
        ScrollView {
            VStack(alignment: .leading, spacing: Palette.spacingMedium) {
                Heading("搜索")
                HStack {
                    Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                    TextField("歌曲、歌手或 UP 主", text: $nav.query)
                        .textFieldStyle(.plain)
                        .focused($focused).submitLabel(.search)
                        .onSubmit { search(.videos) }.accessibilityIdentifier("search.query")
                }.padding(14).background(.thinMaterial, in: RoundedRectangle(cornerRadius: Palette.radiusLarge))
                Chips {
                    Pill("search.video", "视频", client.page?.feed == .videos) { search(.videos) }
                    Pill("search.user", "UP 主", client.page?.feed == .users) { search(.users) }
                    if let searches = client.library?.searches, !searches.isEmpty {
                        IconAction("search.history", "trash", "清除搜索历史") { client.send(.clearSearches) }
                        ForEach(searches, id: \.self) { query in
                            Pill("search.item", query) { nav.query = query; search(.videos) }
                        }
                    }
                }
                if let feed = client.page?.feed, [Feed.videos, .users, .parts, .space].contains(feed) {
                    Results(hero: false)
                } else {
                    ContentUnavailableView("发现更多音乐", systemImage: "headphones",
                                           description: Text("试试搜索喜欢的乐队或 UP 主"))
                }
            }.padding(Palette.spacingMedium)
        }
    }
    private func search(_ feed: Feed) {
        focused = false
        client.send(.browse(feed: feed, query: nav.query))
    }
}

struct Results: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    let hero: Bool
    var commentQuery: String? = nil
    @State private var lastPrefetch: Int?
    private var page: Catalog? {
        guard let commentQuery else { return client.page }
        guard let result = client.commentPage, result.query == commentQuery else { return nil }
        return result
    }
    private var title: String {
        switch page?.feed {
        case .channel: "音乐推荐"
        case .hot: "热歌榜"
        case .newSongs: "新歌速递"
        case .following: "关注动态"
        case .category: "探索分类"
        case .parts: "视频选集"
        default: "音乐排行榜"
        }
    }
    var body: some View {
        let tracks = page?.tracks ?? []
        let rows = page?.details ?? []
        LazyVStack(spacing: Palette.spacingSmall) {
            if hero {
                HStack {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("B I L I   M U S I C").font(.caption.bold())
                        Text(title).font(.title.bold())
                        if !tracks.isEmpty { PlayAll(tracks: tracks).tint(.white.opacity(0.25)) }
                    }
                    Spacer()
                    Cover(url: tracks.first?.coverUrl ?? "", edge: 90)
                        .rotationEffect(.degrees(6)).shadow(radius: 8, y: 6)
                }
                .foregroundStyle(.white).padding(Palette.spacingLarge)
                .background(LinearGradient(colors: [Color(red: 0.32, green: 0.12, blue: 0.32),
                    Palette.colorSecondary, Color(red: 0.2, green: 0.38, blue: 0.64)],
                    startPoint: .leading, endPoint: .bottomTrailing),
                    in: RoundedRectangle(cornerRadius: Palette.radiusExtraLarge))
            } else if let page, [Feed.folders, .folderTracks, .history].contains(page.feed) {
                Chips {
                    if page.feed == .folderTracks {
                        Pill("folder.back", "返回收藏夹") { client.send(.browse(feed: .folders, query: "")) }
                        if !tracks.isEmpty {
                            Pill("playback.folder", "播放全部") { client.send(.playFolder(folder: page.query)) }
                            Pill("folder.import.pick", "导入到歌单") { nav.sheet = .importFolder(page.query) }
                        }
                    }
                    IconAction("library.refresh", "arrow.clockwise", "刷新列表") { client.send(.refreshCatalog) }
                }
            } else if !tracks.isEmpty {
                PlayAll(tracks: tracks).frame(maxWidth: .infinity, alignment: .leading)
            }
            ForEach(rows, id: \.id) { row in
                if page?.feed == .comments {
                    VStack(alignment: .leading, spacing: 5) {
                        Text(row.title).font(.headline)
                        Text(row.subtitle).textSelection(.enabled)
                    }.padding(.vertical, 8).frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("comment.body")
                } else {
                    Button { open(row) } label: {
                        HStack {
                            if !row.image.isEmpty { Cover(url: row.image, edge: 44) }
                            Caption(title: row.title, detail: row.subtitle)
                            Image(systemName: "chevron.forward").foregroundStyle(.secondary)
                        }.frame(minHeight: 48).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityIdentifier(rowTag)
                }
            }
            ForEach(tracks, id: \.id) { track in SongRow(track: track) }
            if (commentQuery == nil || page != nil) && rows.isEmpty && tracks.isEmpty && client.pending.isEmpty {
                ContentUnavailableView("暂无内容", systemImage: "headphones")
                Pill("catalog.retry", "重新加载") {
                    if let commentQuery { client.send(.commentPage(query: commentQuery, append: false)) }
                    else { client.send(.browse(feed: page?.feed ?? .ranking, query: page?.query ?? "")) }
                }
            }
            if page?.hasMore == true {
                Pill("search.more", "加载更多") { loadMore() }.disabled(!client.pending.isEmpty)
            }
        }
        .background {
            GeometryReader { proxy in
                let viewport = proxy.bounds(of: .scrollView) ?? .zero
                Color.clear.onChange(of: viewport.minY) { before, after in
                    let count = tracks.count + rows.count
                    if after > before, after > 0, viewport.maxY >= proxy.size.height - 130,
                       page?.hasMore == true, count > 0, lastPrefetch != count {
                        lastPrefetch = count
                        loadMore()
                    }
                }
            }
        }
        .onChange(of: page?.query) { lastPrefetch = nil }
        .onChange(of: page?.feed) { lastPrefetch = nil }
        .onAppear { if commentQuery == nil { client.send(.catalogVisibility(visible: true)) } }
        .onDisappear { if commentQuery == nil { client.send(.catalogVisibility(visible: false)) } }
    }

    private func loadMore() {
        if commentQuery == nil { client.send(.loadMore) }
        else if let page { client.send(.commentPage(query: page.query, append: true)) }
    }
    private var rowTag: String {
        switch page?.feed {
        case .users: "search.space"
        case .folders: nav.folderTrack == nil ? "library.folder" : "library.folder.add"
        default: "category.select"
        }
    }
    private func open(_ row: Detail) {
        switch page?.feed {
        case .users: client.send(.browse(feed: .space, query: row.id))
        case .category: client.send(.browse(feed: .category, query: row.id))
        case .folders:
            if let track = nav.folderTrack {
                client.send(.addToFolder(folder: row.id, track: track))
                nav.folderTrack = nil
            } else { client.send(.browse(feed: .folderTracks, query: row.id)) }
        default: break
        }
    }
}

struct SongRow: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    let track: Track
    var selected: Bool?
    var toggle: (() -> Void)?
    var body: some View {
        HStack(spacing: 4) {
            Button {
                if let toggle { toggle() } else { client.send(.play(track: track)) }
            } label: {
                HStack(spacing: 12) {
                    if let selected { Image(systemName: selected ? "checkmark.circle.fill" : "circle") }
                    Cover(url: track.coverUrl)
                    Caption(title: track.title, detail: track.artist)
                    if client.player?.current?.track.id == track.id {
                        Image(systemName: "waveform").foregroundStyle(.tint)
                    }
                }.contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityIdentifier("playback.play")
            Favorite(track: track)
            IconAction("track.more", "ellipsis", "更多操作") { nav.sheet = .more(track) }
        }.padding(.vertical, 3)
    }
}

struct Favorite: View {
    @Environment(MusicClient.self) var client
    let track: Track
    var body: some View {
        let liked = client.library?.favorites.contains(where: { $0.id == track.id }) == true
        IconAction("library.favorite", liked ? "heart.fill" : "heart", liked ? "取消喜欢" : "喜欢", active: liked) {
            client.send(.favorite(track: track))
        }
    }
}

struct PlayAll: View {
    @Environment(MusicClient.self) var client
    let tracks: [Track]
    var body: some View {
        Button { client.send(.playAll(tracks: tracks, index: 0)) } label: {
            Label("播放全部", systemImage: "play.fill").font(.headline).padding(.vertical, 3)
        }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
            .disabled(tracks.isEmpty).accessibilityIdentifier("playback.all")
    }
}

struct TrackActions: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    let track: Track
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Cover(url: track.coverUrl)
                    Caption(title: track.title, detail: track.artist)
                    IconAction("sheet.close", "xmark", "关闭") { nav.sheet = nil }
                }
                item("playback.queue.next", "下一首播放", "text.insert") { client.send(.playNext(track: track)) }
                item("playback.queue.add", "加到队列", "text.append") { client.send(.enqueue(track: track)) }
                item("playlist.pick", "加到歌单", "plus.circle") { nav.sheet = .add(track) }
                item("download.start", "下载", "arrow.down.circle") { client.send(.downloadTrack(track: track)) }
                item("playback.parts", "视频选集", "list.number") {
                    nav.select(.discover)
                    client.send(.browse(feed: .parts, query: track.bvid))
                }
                item("playback.comments", "查看评论", "text.bubble") { nav.comments(track, client) }
                item("folder.pick", "加入 B 站收藏夹", "folder.badge.plus") {
                    nav.select(.library)
                    nav.shelf = .online
                    nav.folderTrack = track
                    client.send(.browse(feed: .folders, query: ""))
                }
            }
        }
    }
    private func item(_ id: String, _ title: String, _ icon: String, _ action: @escaping () -> Void) -> some View {
        Button { nav.sheet = nil; action() } label: {
            Label(title, systemImage: icon).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityIdentifier(id)
    }
}
