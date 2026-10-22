import SwiftUI

/// iOS 主界面。
///
/// 使用 iOS 26+ 的 `TabView` 玻璃标签栏 + `tabViewBottomAccessory`：
/// 迷你播放器作为标签栏的液态玻璃配件常驻底部，滚动时标签栏可自动收起，
/// 播放器会跟随玻璃容器一起形变，这是系统原生才有的联动效果。
struct IOSRootView: View {
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var auth: AuthController
    @EnvironmentObject private var sync: SyncController

    @State private var showingSearch = false
    @State private var previousSelection: NavSection = .discover

    var body: some View {
        TabView(selection: $app.selection) {
            NavigationStack {
                DiscoverView()
                    .toolbar {
                        ToolbarItem(placement: .topBarTrailing) {
                            homeMenu
                        }
                    }
            }
            .tabItem { Label("首页", systemImage: "house.fill") }
                .tag(NavSection.discover)

            NavigationStack {
                PodcastsView()
            }
            .tabItem { Label("播客", systemImage: "dot.radiowaves.left.and.right") }
                .tag(NavSection.podcasts)

            IOSLibraryView()
                .tabItem { Label("资料库", systemImage: "square.stack.fill") }
                .tag(NavSection.favorites)

            NavigationStack {
                CategoriesView()
            }
            .tabItem { Label("分类", systemImage: "square.grid.2x2.fill") }
                .tag(NavSection.categories)

            NavigationStack {
                SettingsView()
            }
            .tabItem { Label("设置", systemImage: "gearshape") }
                .tag(NavSection.settings)
        }
        .tabViewStyle(.sidebarAdaptable)
        .tabBarMinimizeBehavior(.onScrollDown)
        .tabViewBottomAccessory(isEnabled: player.currentTrack != nil) {
            IOSMiniPlayer()
        }
        .fullScreenCover(isPresented: $app.showingNowPlaying) {
            NowPlayingView()
                .environmentObject(player)
                .environmentObject(app)
                .environmentObject(auth)
                .environmentObject(sync)
        }
        .fullScreenCover(isPresented: $showingSearch) {
            NavigationStack {
                SearchView()
                    .navigationTitle("搜索")
                    .navigationBarTitleDisplayMode(.inline)
                    .navigationBarBackButtonHidden()
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) {
                            Button("完成") { showingSearch = false }
                        }
                    }
            }
        }
        .onChange(of: app.selection) { _, selection in
            // iOS 原生 TabView 超过 5 项会折叠进 More；桌面路由中的推荐映射到首页。
            if selection == .recommend {
                app.selection = .discover
                return
            }
            if selection == .search {
                showingSearch = true
                app.selection = previousSelection
            } else {
                previousSelection = selection
            }
        }
        .sheet(isPresented: $auth.showLogin) {
            LoginSheet().environmentObject(auth)
        }
        .sheet(isPresented: $app.showingAddToPlaylist) {
            AddToPlaylistSheet()
                .environmentObject(player)
                .environmentObject(app)
        }
        .overlay(alignment: .top) {
            if let toast = app.toast ?? player.toast {
                ToastView(message: toast)
                    .padding(.top, 8)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .animation(Motion.snappy, value: app.toast)
        .animation(Motion.snappy, value: player.toast)
    }

    private var homeMenu: some View {
        Menu {
            Button {
                showingSearch = true
            } label: {
                Label("搜索", systemImage: "magnifyingglass")
            }

            Button {
                app.selection = .recommend
            } label: {
                Label("音乐中心推荐", systemImage: "sparkles")
            }
        } label: {
            Image(systemName: "magnifyingglass")
        }
        .accessibilityIdentifier("ios.home.search")
        .accessibilityLabel("搜索和推荐")
    }
}

/// 标签栏底部配件里的迷你播放器。
struct IOSMiniPlayer: View {
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState

    var body: some View {
        HStack(spacing: 6) {
            Button {
                app.showingNowPlaying = true
            } label: {
                HStack(spacing: 10) {
                    if let track = player.currentTrack {
                        ArtworkView(url: track.coverUrl, size: 30, cornerRadius: 7, showsShadow: false)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(track.title)
                                .font(.system(size: 12, weight: .semibold))
                                .lineLimit(1)
                            Text(track.artist)
                                .font(.system(size: 10.5))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("ios.miniPlayer.open")
            .accessibilityLabel("打开播放页")

            if player.isLoadingAudio {
                ProgressView()
                    .controlSize(.small)
                    .frame(width: 28, height: 28)
            } else {
                Button {
                    player.togglePlay()
                } label: {
                    Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                        .font(.system(size: 15, weight: .semibold))
                        .frame(width: 28, height: 28)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("ios.miniPlayer.play")
                .accessibilityLabel(player.isPlaying ? "暂停" : "播放")
            }

            Button {
                player.next()
            } label: {
                Image(systemName: "forward.fill")
                    .font(.system(size: 14, weight: .semibold))
                    .frame(width: 28, height: 28)
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("ios.miniPlayer.next")
            .accessibilityLabel("下一首")
        }
        .padding(.horizontal, 10)
    }
}

/// iOS 资料库：分段切换最近 / 喜欢 / 歌单 / 历史 / 下载。
struct IOSLibraryView: View {
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var auth: AuthController
    @State private var tab = 0

    private enum LibraryTab: Int, CaseIterable {
        case recent, favorites, playlists, history, downloads

        var title: String {
            switch self {
            case .recent: "最近"
            case .favorites: "喜欢"
            case .playlists: "歌单"
            case .history: "历史"
            case .downloads: "下载"
            }
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("资料库分区", selection: $tab) {
                    ForEach(LibraryTab.allCases, id: \.rawValue) { item in
                        Text(item.title).tag(item.rawValue)
                    }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .accessibilityIdentifier("ios.library.segmented")

                Group {
                    switch LibraryTab(rawValue: tab) {
                    case .recent: RecentView()
                    case .favorites: FavoritesView()
                    case .playlists: PlaylistsView()
                    case .history: HistoryView()
                    case .downloads: DownloadsView()
                    case nil: RecentView()
                    }
                }
            }
            .navigationTitle("资料库")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        if auth.isLoggedIn {
                            app.selection = .settings
                        } else {
                            auth.showLogin = true
                        }
                    } label: {
                        if auth.isLoggedIn {
                            ArtworkView(url: auth.avatar, size: 26, cornerRadius: 13, showsShadow: false)
                        } else {
                            Image(systemName: "person.crop.circle")
                        }
                    }
                }
            }
        }
    }
}
