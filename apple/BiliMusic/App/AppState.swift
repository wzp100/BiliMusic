import SwiftUI
import Combine

/// 全局导航与设置。macOS 用侧边栏选择，iOS 用 TabView 选择，
/// 两者共享同一个 `selection`，切到 iOS 时不会丢上下文。
@MainActor
final class AppState: ObservableObject {
    @Published var selection: NavSection = .discover
    @Published var settings: AppSettings = LibraryStore.settings()
    @Published var searchQuery = ""
    @Published var searchType: SearchType = .video
    @Published var showingQueue = false
    @Published var showingNowPlaying = false
    @Published var showingLogin = false
    @Published var showingAddToPlaylist = false
    @Published var selectedPlaylistID: String?
    @Published var selectedArtist: String?
    @Published var toast: String?

    enum SearchType: String, CaseIterable, Identifiable {
        case video, user
        var id: String { rawValue }
        var label: String { self == .video ? "视频" : "UP 主" }
    }

    private var toastTask: Task<Void, Never>?

    init() {
        NotificationCenter.default.addObserver(
            forName: .biliSettingsChanged, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.settings = LibraryStore.settings() }
        }
    }

    var colorScheme: ColorScheme? {
        switch settings.theme {
        case .light: .light
        case .dark: .dark
        case .system: nil
        }
    }

    func updateSettings(_ patch: (inout AppSettings) -> Void) {
        var next = settings
        patch(&next)
        settings = next
        LibraryStore.saveSettings(next)
    }

    func search(_ query: String, type: SearchType = .video) {
        searchQuery = query
        searchType = type
        selection = .search
    }

    func showToast(_ message: String) {
        toast = message
        toastTask?.cancel()
        toastTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_200_000_000)
            guard !Task.isCancelled else { return }
            self?.toast = nil
        }
    }
}
