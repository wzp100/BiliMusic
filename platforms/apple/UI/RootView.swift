import SwiftUI

enum Destination: String, CaseIterable {
    case discover = "发现", search = "搜索", library = "资料库", preferences = "设置"
    var tag: String {
        switch self {
        case .discover: "nav.discover"
        case .search: "nav.search"
        case .library: "nav.library"
        case .preferences: "nav.settings"
        }
    }
    var icon: String {
        switch self {
        case .discover: "sparkles"
        case .search: "magnifyingglass"
        case .library: "rectangle.stack.fill"
        case .preferences: "gearshape.fill"
        }
    }
}
enum Shelf { case playlists, favorites, recent, downloads, online }
enum Panel { case player, queue, lyrics, comments(query: String) }
enum Sheet: Identifiable {
    case playlist(Playlist?), add(Track), more(Track), importFolder(String)
    var id: String {
        switch self {
        case .playlist(let value): "edit-" + (value?.id ?? "new")
        case .importFolder(let id): "folder-" + id
        case .add(let value): "add-" + value.id
        case .more(let value): "more-" + value.id
        }
    }
}

@MainActor @Observable
final class Navigation {
    var destination = Destination.discover
    var shelf = Shelf.playlists
    var panel: Panel?
    var reading = false
    var sheet: Sheet?
    var playlistID: String?
    var query = ""
    var folderTrack: Track?
    var prompt: String?
    var confirmed: (() -> Void)?
    func confirm(_ title: String, _ action: @escaping () -> Void) {
        prompt = title
        confirmed = action
    }
    func select(_ page: Destination) {
        panel = nil
        playlistID = nil
        folderTrack = nil
        destination = page
    }
    func comments(_ track: Track, _ client: MusicClient) {
        let query = (track.aid ?? track.bvid).trimmingCharacters(in: .whitespacesAndNewlines)
        panel = .comments(query: query)
        client.send(.commentPage(query: query, append: false))
    }
}

struct RootView: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        @Bindable var nav = nav
        GeometryReader { geo in
            let sidebar = geo.size.width >= Palette.layoutCompact
            let extended = client.settings?.sidebarState == .expanded ||
                (geo.size.width >= Palette.layoutWide && client.settings?.sidebarState != .collapsed)
            VStack(spacing: 0) {
                if !client.pending.isEmpty {
                    HStack {
                        ProgressView().controlSize(.small)
                        Text("正在加载").font(.caption)
                        Button("取消") { client.pending.forEach { client.send(.cancel(request: $0)) } }
                    }.padding(4).accessibilityIdentifier("loading")
                }
                if let panel = nav.panel {
                    switch panel {
                    case .player: ExpandedPlayer()
                    case .queue: QueuePanel()
                    case .lyrics: LyricTools()
                    case .comments(let query):
                        PanelHeading(title: "评论")
                        ScrollView { Results(hero: false, commentQuery: query).padding() }
                    }
                } else {
                    HStack(spacing: 0) {
                        if sidebar {
                            VStack(alignment: .leading, spacing: 12) {
                                HStack {
                                    Image(systemName: "waveform").foregroundStyle(Palette.colorPrimary)
                                    if extended { Text("BiliMusic") }
                                }.font(.title2.bold()).padding(.vertical, 18).padding(.leading, 12)
                                ScrollView(showsIndicators: false) {
                                    LazyVStack(alignment: .leading, spacing: 10) {
                                        links(extended: extended, bottom: false)
                                        Divider()
                                        playlistShortcuts(extended: extended)
                                    }
                                }
                                #if os(macOS)
                                DesktopControls()
                                #endif
                            }
                            .padding(.horizontal, 8).padding(.bottom, 12)
                            .frame(width: extended ? Palette.layoutSidebar : 82)
                            .background(.thinMaterial)
                            Divider()
                        }
                        Group {
                            switch nav.destination {
                            case .discover: Discovery()
                            case .search: FindMusic()
                            case .library: LibraryView()
                            case .preferences: PreferencesView()
                            }
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    }
                    Divider()
                    MiniPlayer(wide: sidebar)
                    if !sidebar {
                        HStack(spacing: 0) { links(extended: false, bottom: true) }
                            .padding(.bottom, 4).background(.bar)
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .background((scheme == .dark ? Palette.colorDark : Palette.colorLight).ignoresSafeArea())
            .overlay(alignment: .bottom) { notice }
        }
        .tint(scheme == .dark ? Palette.colorNightAction : Palette.colorAction)
        .sheet(item: $nav.sheet) { presented in
            Group {
                switch presented {
                case .playlist(let old): PlaylistEditor(old: old)
                case .add(let track): TargetPlaylist(track: track)
                case .importFolder(let folder): TargetPlaylist(folder: folder)
                case .more(let track): TrackActions(track: track)
                }
            }
            .padding(Palette.spacingLarge)
            #if os(macOS)
            .frame(minWidth: 400, minHeight: 350)
            #else
            .presentationDetents([.medium, .large])
            #endif
        }
        .alert(nav.prompt ?? "", isPresented: Binding(get: { nav.prompt != nil }, set: { if !$0 { nav.prompt = nil } })) {
            Button("取消", role: .cancel) { nav.confirmed = nil }
            Button("确定", role: .destructive) { nav.confirmed?(); nav.confirmed = nil }
                .accessibilityIdentifier("confirm")
        }
    }

    @ViewBuilder private var notice: some View {
        if !client.message.isEmpty {
            let text = client.message
            Button { client.message = "" } label: {
                Text(text).padding(12).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            }.buttonStyle(.plain).accessibilityIdentifier("notice").padding(.bottom, 32)
                .task(id: text) {
                    try? await Task.sleep(for: .seconds(4))
                    if !Task.isCancelled && client.message == text { client.message = "" }
                }
        }
    }

    @ViewBuilder private func playlistShortcuts(extended: Bool) -> some View {
        HStack(spacing: 4) {
            if extended { Text("我的歌单").font(.subheadline.bold()).foregroundStyle(.secondary) }
            Spacer(minLength: 0)
            IconAction("library.sidebar.create", "plus", "新建歌单") {
                nav.select(.library)
                nav.shelf = .playlists
                nav.sheet = .playlist(nil)
            }
            if !extended { Spacer(minLength: 0) }
        }.padding(.horizontal, extended ? 10 : 0)
        ForEach(client.library?.playlists ?? [], id: \.id) { entry in
            let selected = nav.destination == .library && nav.playlistID == entry.id
            Button {
                nav.select(.library)
                nav.shelf = .playlists
                nav.playlistID = entry.id
            } label: {
                HStack {
                    Cover(url: entry.coverUrl.isEmpty ? (entry.tracks.first?.coverUrl ?? "") : entry.coverUrl, edge: 34)
                    if extended { Text(entry.name).font(.subheadline).lineLimit(1) }
                }
                .frame(maxWidth: .infinity, minHeight: 44, alignment: extended ? .leading : .center)
                .padding(.horizontal, 6)
                .background(selected ? Color.accentColor.opacity(0.12) : .clear, in: RoundedRectangle(cornerRadius: 10))
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain).accessibilityIdentifier("library.sidebar.open")
            .accessibilityLabel(entry.name).help(entry.name)
        }
    }

    private func links(extended: Bool, bottom: Bool) -> some View {
        ForEach(Destination.allCases, id: \.self) { page in
            let selected = nav.destination == page
            Button {
                nav.select(page)
                if page == .discover && client.page?.feed != .ranking { client.send(.browse(feed: .ranking, query: "")) }
            } label: {
                let layout = extended ? AnyLayout(HStackLayout(spacing: 12)) : AnyLayout(VStackLayout(spacing: 4))
                layout {
                    Image(systemName: page.icon).font(.title3).frame(width: 26)
                    Text(page.rawValue).font(extended ? .headline : .caption).lineLimit(1)
                }
                .padding(extended ? 12 : 6)
                .frame(maxWidth: .infinity, alignment: extended ? .leading : .center)
                .contentShape(Rectangle())
                .foregroundStyle(selected ? Color.accentColor : Color.secondary)
                .background(selected && !bottom ? Color.accentColor.opacity(0.1) : .clear, in: RoundedRectangle(cornerRadius: 12))
            }
            .buttonStyle(.plain).accessibilityIdentifier(page.tag)
        }
    }
}
