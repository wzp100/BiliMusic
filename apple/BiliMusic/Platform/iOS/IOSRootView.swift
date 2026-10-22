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

    var body: some View {
        TabView(selection: $app.selection) {
            DiscoverView()
                .tabItem { Label("发现", systemImage: "house.fill") }
                .tag(NavSection.discover)

            RecommendView()
                .tabItem { Label("推荐", systemImage: "sparkles") }
                .tag(NavSection.recommend)

            SearchView()
                .tabItem { Label("搜索", systemImage: "magnifyingglass") }
                .tag(NavSection.search)

            IOSLibraryView()
                .tabItem { Label("资料库", systemImage: "square.stack.fill") }
                .tag(NavSection.favorites)

            CategoriesView()
                .tabItem { Label("分类", systemImage: "square.grid.2x2.fill") }
                .tag(NavSection.categories)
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

/// iOS 资料库：分段切换最近 / 喜欢 / 歌单 / 历史。
struct IOSLibraryView: View {
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var auth: AuthController
    @State private var tab = 0

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("", selection: $tab) {
                    Text("最近").tag(0)
                    Text("喜欢").tag(1)
                    Text("歌单").tag(2)
                    Text("历史").tag(3)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)

                Group {
                    switch tab {
                    case 0: RecentView()
                    case 1: FavoritesView()
                    case 2: PlaylistsView()
                    default: HistoryView()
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
