import SwiftUI

@main @MainActor
struct BiliMusicApp: App {
    @State private var client = MusicClient()
    @State private var nav = Navigation()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        #if os(macOS)
        Window("BiliMusic", id: "main") {
            main.frame(minWidth: 520, minHeight: 440)
                .onReceive(NotificationCenter.default.publisher(for: NSApplication.willTerminateNotification)) { _ in
                    client.stop()
                }
        }
        .defaultSize(width: 1080, height: 740)
        .commands {
            CommandMenu("播放") {
                if client.startup == .ready {
                    Button("播放 / 暂停") { client.send(client.player?.wantsPlay == true ? .pause : .resume) }
                        .keyboardShortcut(.space, modifiers: [])
                    Button("下一首") { client.send(.next) }.keyboardShortcut(.rightArrow, modifiers: .command)
                    Button("上一首") { client.send(.previous) }.keyboardShortcut(.leftArrow, modifiers: .command)
                }
            }
        }
        MenuBarExtra("BiliMusic", systemImage: "waveform") {
            Tray().environment(client).environment(nav)
        }
        #else
        WindowGroup {
            main.onReceive(NotificationCenter.default.publisher(for: UIApplication.willTerminateNotification)) { _ in
                client.stop()
            }
        }
        #endif
    }

    private var main: some View {
        VStack(spacing: 0) {
            if let warning = client.credentialWarning {
                Text(warning).font(.callout).padding(10).frame(maxWidth: .infinity)
                    .background(.thinMaterial).accessibilityIdentifier("storage.warning")
            }
            switch client.startup {
            case .opening:
                ProgressView("正在打开资料库…").accessibilityIdentifier("startup.loading")
            case .failed(let reason):
                ContentUnavailableView {
                    Label(reason, systemImage: "exclamationmark.triangle").accessibilityIdentifier("startup.failed")
                } description: {
                    Text("请检查可用空间和应用访问权限，保留现有数据后重试。")
                } actions: {
                    Button("重试") {
                        nav = Navigation()
                        Task { await client.start() }
                    }.accessibilityIdentifier("startup.retry")
                }
            case .ready:
                RootView()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .environment(client)
        .environment(nav)
        .preferredColorScheme(client.settings?.theme == .dark ? .dark : client.settings?.theme == .light ? .light : nil)
        .task { await client.start() }
        .onChange(of: phase) { _, next in
            if next == .active { client.send(.foreground) }
            if next == .background { client.send(.background) }
        }
    }
}
