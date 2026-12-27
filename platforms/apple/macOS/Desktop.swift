import AppKit
import SwiftUI

@MainActor
private enum MainWindow {
    // Opening a MenuBarExtra can leave NSApp.mainWindow nil. Retain only a
    // weak reference so closing the SwiftUI scene still releases its window.
    static weak var hidden: NSWindow?

    static func hide() {
        guard let window = NSApp.mainWindow else { return }
        hidden = window
        window.orderOut(nil)
    }

    static func restore(_ openWindow: OpenWindowAction) {
        NSApp.unhide(nil)
        if let hidden {
            if hidden.isMiniaturized { hidden.deminiaturize(nil) }
            hidden.makeKeyAndOrderFront(nil)
            Self.hidden = nil
        } else {
            openWindow(id: "main")
        }
        NSApp.activate()
    }
}

struct Tray: View {
    @Environment(MusicClient.self) var client
    @Environment(\.openWindow) private var openWindow
    var body: some View {
        Text(client.player?.current?.track.title ?? "BiliMusic")
        Button("打开主窗口") { MainWindow.restore(openWindow) }.accessibilityIdentifier("tray.show")
        if client.startup == .ready {
            Button(client.player?.wantsPlay == true ? "暂停" : "继续播放") {
                client.send(client.player?.wantsPlay == true ? .pause : .resume)
            }.accessibilityIdentifier("playback.system")
            Button("上一首") { client.send(.previous) }
            Button("下一首") { client.send(.next) }
            Button(Overlay.shared.shown ? "关闭桌面歌词" : "桌面歌词") { Overlay.shared.toggle(client) }
                .accessibilityIdentifier("tray.lyrics")
        }
        Divider()
        Button("退出") { NSApp.terminate(nil) }.keyboardShortcut("q")
    }
}

struct DesktopControls: View {
    @Environment(MusicClient.self) var client
    @State private var fullScreen = false
    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 0) { controls }
            VStack(spacing: 0) { controls }
        }
        .onAppear { fullScreen = NSApp.mainWindow?.styleMask.contains(.fullScreen) == true }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didEnterFullScreenNotification)) { event in
            if let window = event.object as? NSWindow, window === NSApp.mainWindow { fullScreen = true }
        }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didExitFullScreenNotification)) { event in
            if let window = event.object as? NSWindow, window === NSApp.mainWindow { fullScreen = false }
        }
    }
    @ViewBuilder private var controls: some View {
        IconAction("lyrics.desktop", "captions.bubble", "桌面歌词", active: Overlay.shared.shown) {
            Overlay.shared.toggle(client)
        }
        IconAction("playback.fullscreen",
                   fullScreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right",
                   fullScreen ? "退出全屏" : "全屏", active: fullScreen) {
            NSApp.mainWindow?.toggleFullScreen(nil)
        }
        IconAction("playback.tray", "menubar.arrow.up.rectangle", "收到菜单栏") { MainWindow.hide() }
    }
}

@MainActor @Observable
private final class Overlay {
    static let shared = Overlay()
    @ObservationIgnored private var panel: NSPanel?
    private(set) var shown = false
    func toggle(_ client: MusicClient) {
        if shown {
            panel?.orderOut(nil)
            shown = false
            return
        }
        if panel == nil {
            let next = NSPanel(contentRect: NSRect(x: 0, y: 0, width: 520, height: 84),
                               styleMask: [.nonactivatingPanel, .borderless, .resizable],
                               backing: .buffered, defer: false)
            next.isReleasedWhenClosed = false
            next.isFloatingPanel = true
            next.hidesOnDeactivate = false
            next.isMovableByWindowBackground = true
            next.level = .floating
            next.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
            next.backgroundColor = .clear
            next.isOpaque = false
            next.contentMinSize = NSSize(width: 256, height: 64)
            next.contentView = NSHostingView(rootView: OverlayLine().environment(client))
            next.center()
            next.setFrameAutosaveName("BiliMusic.Lyrics")
            panel = next
        }
        panel?.orderFrontRegardless()
        shown = true
    }
}

private struct OverlayLine: View {
    @Environment(MusicClient.self) var client
    @Environment(\.colorScheme) private var system
    @ScaledMetric(relativeTo: .title3) private var fontSize = Palette.lyricsActiveFontSize
    var body: some View {
        let scheme: ColorScheme = client.settings?.theme == .light ? .light :
            client.settings?.theme == .dark ? .dark : system
        HStack {
            GeometryReader { bounds in
                ScrollView {
                    Text(line).font(.system(size: fontSize, weight: .semibold))
                        .frame(maxWidth: .infinity, minHeight: bounds.size.height)
                        .multilineTextAlignment(.center)
                        .accessibilityIdentifier("desktop.line")
                }
                .scrollBounceBehavior(.basedOnSize)
                .id(line)
            }
            IconAction("desktop.close", "xmark.circle", "关闭") { Overlay.shared.toggle(client) }
        }
        .padding(12)
        .background((scheme == .dark ? Palette.colorDark : Palette.colorLight).opacity(0.94),
                    in: RoundedRectangle(cornerRadius: Palette.radiusLarge))
        .environment(\.colorScheme, scheme)
    }
    private var line: String {
        if let current = client.line, let lyrics = client.lyrics,
           lyrics.trackId == client.player?.current?.track.id, lyrics.lines.indices.contains(Int(current)) {
            return lyrics.lines[Int(current)].text
        }
        return client.player?.current?.track.title ?? "BiliMusic"
    }
}
