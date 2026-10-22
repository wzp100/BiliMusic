import SwiftUI

@main
struct BiliMusicApp: App {
    @StateObject private var app = AppState()
    @StateObject private var player = PlayerController()
    @StateObject private var auth = AuthController()
    @StateObject private var sync = SyncController()

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(app)
                .environmentObject(player)
                .environmentObject(auth)
                .environmentObject(sync)
                .preferredColorScheme(app.colorScheme)
                #if os(macOS)
                .frame(minWidth: 900, minHeight: 620)
                #endif
        }
        #if os(macOS)
        .windowStyle(.hiddenTitleBar)
        .windowToolbarStyle(.unifiedCompact)
        #endif
        .commands {
            #if os(macOS)
            CommandGroup(replacing: .newItem) {}
            PlayerCommands(player: player, app: app)
            #endif
        }

        #if os(macOS)
        MenuBarExtra("BiliMusic", systemImage: "music.note") {
            MenuBarPlayerView()
                .environmentObject(player)
                .environmentObject(app)
        }
        .menuBarExtraStyle(.window)
        #endif
    }
}

/// 按平台分派根视图。
struct RootView: View {
    var body: some View {
        #if os(macOS)
        MacRootView()
        #else
        IOSRootView()
        #endif
    }
}

/// 菜单栏/状态栏迷你播放器。
struct MenuBarPlayerView: View {
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let track = player.currentTrack {
                HStack(spacing: 10) {
                    ArtworkView(url: track.coverUrl, size: 44, cornerRadius: 8, showsShadow: false)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(track.title).font(.system(size: 12.5, weight: .semibold)).lineLimit(1)
                        Text(track.artist).font(.system(size: 11)).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }

                HStack(spacing: 18) {
                    Button { player.previous() } label: { Image(systemName: "backward.fill") }
                    Button { player.togglePlay() } label: {
                        Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                    }
                    Button { player.next() } label: { Image(systemName: "forward.fill") }
                    Spacer()
                    Button { app.showingNowPlaying = true } label: {
                        Image(systemName: "arrow.up.left.and.arrow.down.right")
                    }
                }
                .buttonStyle(.plain)
            } else {
                Text("未在播放").font(.system(size: 12)).foregroundStyle(.secondary)
            }
        }
        .padding(14)
        .frame(width: 280)
    }
}

/// 全局快捷键：空格播放/暂停，方向键切歌。
struct PlayerCommands: Commands {
    let player: PlayerController
    let app: AppState

    var body: some Commands {
        CommandMenu("播放") {
            Button(player.isPlaying ? "暂停" : "播放") {
                player.togglePlay()
            }
            .keyboardShortcut(.space, modifiers: [])

            Button("上一首") { player.previous() }
                .keyboardShortcut(.leftArrow, modifiers: [.command])
            Button("下一首") { player.next() }
                .keyboardShortcut(.rightArrow, modifiers: [.command])
            Divider()
            Button("随机播放") { player.toggleShuffled() }
                .keyboardShortcut("s", modifiers: [.command, .shift])
            Button("循环模式") { player.cycleRepeatMode() }
                .keyboardShortcut("r", modifiers: [.command, .shift])
            Divider()
            Button("搜索") { app.selection = .search }
                .keyboardShortcut("f", modifiers: .command)
        }
    }
}
