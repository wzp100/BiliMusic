import SwiftUI

/// macOS 主界面：玻璃侧边栏 + 内容区 + 底部播放栏。
struct MacRootView: View {
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var auth: AuthController
    @EnvironmentObject private var sync: SyncController

    @State private var sidebarCollapsed = LibraryStore.settings().sidebarState == .collapsed
    @State private var windowWidth: CGFloat = 1200

    var body: some View {
        NavigationSplitView(columnVisibility: Binding(
            get: { sidebarCollapsed ? .detailOnly : .all },
            set: { sidebarCollapsed = $0 == .detailOnly }
        )) {
            MacSidebar()
                .navigationSplitViewColumnWidth(min: 210, ideal: 244, max: 290)
        } detail: {
            VStack(spacing: 0) {
                MacToolbar()
                Divider().opacity(0.25)
                content
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                if player.currentTrack != nil || !player.queue.isEmpty {
                    PlayerBar()
                        .environmentObject(player)
                        .environmentObject(app)
                        .environmentObject(auth)
                        .environmentObject(sync)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .background {
                WindowWidthReader { width in
                    windowWidth = width
                    collapseSidebarIfNeeded(for: width)
                }
            }
            .background(AppBackground())
            .navigationTitle(app.selection.label)
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    accountMenu
                }
            }
        }
        .navigationSplitViewStyle(.balanced)
        .toolbarBackground(.hidden, for: .windowToolbar)
        .onChange(of: app.settings.sidebarState) { _, state in
            switch state {
            case .expanded: sidebarCollapsed = false
            case .collapsed: sidebarCollapsed = true
            case .auto: break
            }
        }
        .sheet(isPresented: $app.showingNowPlaying) {
            NowPlayingView()
                .environmentObject(player)
                .environmentObject(app)
                .environmentObject(auth)
                .environmentObject(sync)
                .frame(
                    minWidth: 900,
                    idealWidth: 1040,
                    minHeight: 640,
                    idealHeight: 720
                )
                .presentationSizing(.fitted)
        }
        .sheet(isPresented: $auth.showLogin) {
            LoginSheet()
                .environmentObject(auth)
        }
        .sheet(isPresented: $app.showingAddToPlaylist) {
            AddToPlaylistSheet()
                .environmentObject(player)
                .environmentObject(app)
        }
        .overlay(alignment: .top) {
            if let toast = app.toast ?? player.toast {
                ToastView(message: toast)
                    .padding(.top, 12)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .animation(Motion.snappy, value: app.toast)
        .animation(Motion.snappy, value: player.toast)
        .preferredColorScheme(app.colorScheme)
    }

    private func collapseSidebarIfNeeded(for width: CGFloat) {
        let shouldCollapse = width < 760
        guard shouldCollapse != sidebarCollapsed else { return }
        sidebarCollapsed = shouldCollapse
    }

    @ViewBuilder
    private var content: some View {
        switch app.selection {
        case .discover:
            DiscoverView()
        case .recommend:
            RecommendView()
        case .podcasts:
            PodcastsView()
        case .categories:
            CategoriesView()
        case .recent:
            RecentView()
        case .history:
            HistoryView()
        case .favorites:
            FavoritesView()
        case .downloads:
            DownloadsView()
                .environmentObject(player)
        case .playlists:
            NavigationStack {
                PlaylistsView()
            }
        case .search:
            SearchView()
        case .settings:
            SettingsView()
        }
    }

    private var accountMenu: some View {
        Menu {
            if auth.isLoggedIn {
                Text(auth.username)
                Divider()
                Button("退出登录", systemImage: "rectangle.portrait.and.arrow.right") {
                    auth.logout()
                }
            } else {
                Button("扫码登录", systemImage: "qrcode") { auth.showLogin = true }
            }
            Divider()
            Button("设置", systemImage: "gearshape") { app.selection = .settings }
        } label: {
            if auth.isLoggedIn {
                ArtworkView(url: auth.avatar, size: 24, cornerRadius: 12, showsShadow: false)
            } else {
                Image(systemName: "person.crop.circle")
            }
        }
    }
}

private struct WindowWidthReader: View {
    let onChange: (CGFloat) -> Void

    var body: some View {
        GeometryReader { proxy in
            Color.clear
                .onAppear { onChange(proxy.size.width) }
                .onChange(of: proxy.size.width) { _, width in onChange(width) }
        }
    }
}

/// 侧边栏：导航分组 + 歌单快捷入口 + 账号卡片。
struct MacSidebar: View {
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var auth: AuthController
    @State private var playlists: [Playlist] = LibraryStore.playlists()
    @State private var creating = false
    @State private var newName = ""

    var body: some View {
        List(selection: Binding(
            get: { app.selection },
            set: { if let value = $0 { app.selection = value } }
        )) {
            Section {
                ForEach(NavSection.groups[0].items) { item in
                    navRow(item)
                }
            } header: {
                Text(NavSection.groups[0].title)
                    .font(.system(size: 10.5, weight: .semibold))
                    .foregroundStyle(.secondary)
            }

            Section {
                ForEach(NavSection.groups[1].items) { item in
                    navRow(item)
                }
            } header: {
                Text(NavSection.groups[1].title)
                    .font(.system(size: 10.5, weight: .semibold))
                    .foregroundStyle(.secondary)
            }

            Section {
                navRow(.playlists)
                ForEach(playlists) { playlist in
                    Button {
                        app.selectedPlaylistID = playlist.id
                        app.selection = .playlists
                    } label: {
                        Label {
                            Text(playlist.name).lineLimit(1)
                        } icon: {
                            Image(systemName: "music.note")
                        }
                    }
                    .buttonStyle(.plain)
                }
                Button {
                    creating = true
                } label: {
                    Label("新建歌单", systemImage: "plus")
                        .font(.system(size: 12))
                }
                .buttonStyle(.plain)
                .foregroundStyle(BiliTheme.primary)
            } header: {
                HStack {
                    Text("歌单")
                        .font(.system(size: 10.5, weight: .semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        creating = true
                    } label: {
                        Image(systemName: "plus")
                            .font(.system(size: 10, weight: .semibold))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .listStyle(.sidebar)
        .scrollContentBackground(.hidden)
        .safeAreaInset(edge: .bottom) {
            accountFooter
        }
        .onReceive(NotificationCenter.default.publisher(for: .biliPlaylistsChanged)) { _ in
            playlists = LibraryStore.playlists()
        }
        .sheet(isPresented: $creating) {
            VStack(alignment: .leading, spacing: 16) {
                Text("新建歌单").font(.system(size: 17, weight: .bold))
                TextField("歌单名称", text: $newName)
                    .textFieldStyle(.roundedBorder)
                HStack {
                    Spacer()
                    Button("取消") { creating = false }
                    Button("创建") {
                        let playlist = LibraryStore.createPlaylist(name: newName)
                        newName = ""
                        creating = false
                        playlists = LibraryStore.playlists()
                        app.selectedPlaylistID = playlist.id
                        app.selection = .playlists
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(BiliTheme.primary)
                    .disabled(newName.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .padding(22)
            .frame(width: 340)
        }
    }

    private func navRow(_ item: NavSection) -> some View {
        Label(item.label, systemImage: item.symbol)
            .tag(item)
    }

    private var accountFooter: some View {
        Button {
            if auth.isLoggedIn {
                app.selection = .settings
            } else {
                auth.showLogin = true
            }
        } label: {
            HStack(spacing: 9) {
                if auth.isLoggedIn {
                    ArtworkView(url: auth.avatar, size: 28, cornerRadius: 14, showsShadow: false)
                } else {
                    Image(systemName: "person.crop.circle.fill")
                        .font(.system(size: 26))
                        .foregroundStyle(.secondary)
                }
                VStack(alignment: .leading, spacing: 0) {
                    Text(auth.username)
                        .font(.system(size: 12, weight: .medium))
                        .lineLimit(1)
                    Text(auth.isLoggedIn ? "Bilibili 已连接" : "点击登录")
                        .font(.system(size: 10))
                        .foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                Image(systemName: "gearshape")
                    .font(.system(size: 11))
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .glassSurface(cornerRadius: 12, interactive: true)
        .padding(10)
    }
}

/// 内容区顶栏：搜索、刷新与设置。
struct MacToolbar: View {
    @EnvironmentObject private var app: AppState
    @State private var query = ""

    var body: some View {
        HStack(spacing: 12) {
            Text(app.selection.label)
                .font(.system(size: 16, weight: .bold))
                .frame(minWidth: 90, alignment: .leading)

            Spacer()

            HStack(spacing: 7) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                TextField("搜索音乐、UP 主", text: $query)
                    .textFieldStyle(.plain)
                    .font(.system(size: 12.5))
                    .frame(minWidth: 100, idealWidth: 210, maxWidth: 210)
                    .onSubmit {
                        guard !query.trimmingCharacters(in: .whitespaces).isEmpty else { return }
                        app.search(query)
                    }
                if !query.isEmpty {
                    Button {
                        query = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .font(.system(size: 11))
                            .foregroundStyle(.tertiary)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 11)
            .padding(.vertical, 7)
            .glassSurface(cornerRadius: 10)
            .frame(maxWidth: 270)

            Button {
                app.selection = .settings
            } label: {
                Image(systemName: "gearshape")
                    .font(.system(size: 13))
                    .frame(width: 30, height: 30)
            }
            .buttonStyle(.plain)
            .glassSurface(cornerRadius: 15, interactive: true)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity)
    }
}

/// 背景：柔和渐变 + 光斑，为玻璃层提供可折射的内容。
struct AppBackground: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        ZStack {
            LinearGradient(
                colors: colorScheme == .dark
                    ? [Color(hex: 0x111114), Color(hex: 0x17161C), Color(hex: 0x1B1620)]
                    : [Color(hex: 0xF7F8FB), Color(hex: 0xFDF4F7), Color(hex: 0xF3F6FD)],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )

            Circle()
                .fill(BiliTheme.primary.opacity(colorScheme == .dark ? 0.16 : 0.13))
                .frame(width: 420, height: 420)
                .blur(radius: 110)
                .offset(x: -260, y: -200)

            Circle()
                .fill(BiliTheme.accent.opacity(colorScheme == .dark ? 0.12 : 0.1))
                .frame(width: 460, height: 460)
                .blur(radius: 130)
                .offset(x: 300, y: 240)
        }
        .ignoresSafeArea()
    }
}
