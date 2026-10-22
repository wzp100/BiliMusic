import SwiftUI
import UniformTypeIdentifiers

// MARK: - 最近播放

struct RecentView: View {
    @EnvironmentObject private var player: PlayerController
    @State private var tracks: [Track] = LibraryStore.recentTracks()

    var body: some View {
        PageShell {
            MusicHero(
                eyebrow: "Recently Played",
                title: "最近播放",
                subtitle: tracks.isEmpty
                    ? "播放歌曲后，最近听过的内容会在这里聚合。"
                    : "继续回到刚刚听过的 \(tracks.count) 首音乐。",
                image: tracks.first?.coverUrl,
                tone: .blue,
                action: tracks.isEmpty ? nil : AnyView(
                    HStack(spacing: 10) {
                        ActionButton(title: "播放全部", systemImage: "play.fill") {
                            player.playAll(tracks)
                        }
                        ActionButton(title: "清空", systemImage: "trash", tone: .subtle) {
                            LibraryStore.saveRecentTracks([])
                            tracks = []
                        }
                    }
                )
            )

            if tracks.isEmpty {
                EmptyStateView(systemImage: "clock", title: "暂无播放记录", message: "播放歌曲后将在此显示。")
            } else {
                MusicSection(title: "播放记录", systemImage: "clock.fill") {
                    VStack(spacing: 1) {
                        ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                            TrackRow(
                                track: track,
                                index: index + 1,
                                isCurrent: player.currentTrack?.id == track.id,
                                isPlaying: player.isPlaying
                            ) {
                                player.playNow(track)
                            }
                        }
                    }
                }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .biliPlayerStateChanged)) { _ in
            tracks = LibraryStore.recentTracks()
        }
    }
}

// MARK: - 我喜欢

struct FavoritesView: View {
    @EnvironmentObject private var player: PlayerController
    @State private var tracks: [Track] = LibraryStore.favoriteTracks()

    var body: some View {
        PageShell {
            MusicHero(
                eyebrow: "Favorites",
                title: "我喜欢",
                subtitle: tracks.isEmpty
                    ? "点击歌曲旁的心形按钮收藏喜欢的音乐。"
                    : "收藏的 \(tracks.count) 首歌曲都在这里。",
                image: tracks.first?.coverUrl,
                tone: .red,
                action: tracks.isEmpty ? nil : AnyView(
                    ActionButton(title: "播放全部", systemImage: "play.fill") {
                        player.playAll(tracks)
                    }
                )
            )

            if tracks.isEmpty {
                EmptyStateView(
                    systemImage: "heart",
                    title: "暂无收藏",
                    message: "喜欢的歌曲会以更精致的列表在这里出现。"
                )
            } else {
                MusicSection(title: "收藏曲目", systemImage: "heart.fill") {
                    VStack(spacing: 1) {
                        ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                            TrackRow(
                                track: track,
                                index: index + 1,
                                isCurrent: player.currentTrack?.id == track.id,
                                isPlaying: player.isPlaying,
                                trailing: {
                                    HStack(spacing: 6) {
                                        LikeButton(track: track)
                                        Button {
                                            tracks = LibraryStore.removeFavorite(id: track.id)
                                        } label: {
                                            Image(systemName: "xmark")
                                                .font(.system(size: 12, weight: .semibold))
                                                .foregroundStyle(.secondary)
                                                .frame(width: 28, height: 28)
                                        }
                                        .buttonStyle(.plain)
                                        .help("取消收藏")
                                    }
                                },
                                onPlay: { player.playNow(track) }
                            )
                        }
                    }
                }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .biliFavoritesChanged)) { _ in
            tracks = LibraryStore.favoriteTracks()
        }
    }
}

// MARK: - B站历史记录

struct HistoryView: View {
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var auth: AuthController

    @State private var tracks: [Track] = []
    @State private var cursor = HistoryCursor()
    @State private var hasMore = false
    @State private var loading = true
    @State private var loadingMore = false
    @State private var error: String?

    var body: some View {
        PageShell {
            MusicHero(
                eyebrow: "Bilibili History",
                title: "历史记录",
                subtitle: auth.isLoggedIn
                    ? "与 B站同步的观看记录，其他端播放过的内容也会出现在这里。"
                    : "登录 B站后可同步官方观看历史。",
                image: tracks.first?.coverUrl,
                tone: .purple,
                action: tracks.isEmpty ? nil : AnyView(
                    ActionButton(title: "播放全部", systemImage: "play.fill") {
                        player.playAll(tracks)
                    }
                )
            )

            if !auth.isLoggedIn {
                VStack(spacing: 12) {
                    EmptyStateView(
                        systemImage: "person.crop.circle.badge.exclamationmark",
                        title: "需要登录",
                        message: "登录 B站账号后即可读取官方历史记录。"
                    )
                    ActionButton(title: "扫码登录", systemImage: "qrcode") {
                        auth.showLogin = true
                    }
                }
            } else if loading {
                LoadingState(label: "正在同步历史记录")
            } else if let error {
                ErrorState(message: error) { Task { await load(reset: true) } }
            } else if tracks.isEmpty {
                EmptyStateView(systemImage: "clock.arrow.circlepath", title: "暂无历史", message: "在 B站观看或播放内容后，这里会出现记录。")
            } else {
                MusicSection(title: "最近观看", systemImage: "clock.arrow.circlepath") {
                    VStack(spacing: 1) {
                        ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                            TrackRow(
                                track: track,
                                index: index + 1,
                                isCurrent: player.currentTrack?.id == track.id,
                                isPlaying: player.isPlaying
                            ) {
                                player.playNow(track)
                            }
                        }
                    }
                    if hasMore {
                        HStack {
                            Spacer()
                            if loadingMore {
                                ProgressView().controlSize(.small)
                            } else {
                                ActionButton(title: "加载更多", tone: .subtle) {
                                    Task { await load(reset: false) }
                                }
                            }
                            Spacer()
                        }
                        .padding(.top, 10)
                    }
                }
            }
        }
        .task {
            if auth.isLoggedIn, tracks.isEmpty { await load(reset: true) }
        }
        .onChange(of: auth.isLoggedIn) { _, loggedIn in
            if loggedIn { Task { await load(reset: true) } } else { tracks = [] }
        }
    }

    private func load(reset: Bool) async {
        if reset {
            loading = true
            cursor = HistoryCursor()
        } else {
            guard hasMore, !loadingMore else { return }
            loadingMore = true
        }
        error = nil
        do {
            let page = try await BiliHistoryAPI.cursor(cursor, pageSize: 30)
            tracks = reset ? page.tracks : tracks + page.tracks.filter { incoming in
                !tracks.contains { $0.id == incoming.id }
            }
            cursor = page.cursor
            hasMore = page.hasMore
        } catch {
            self.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
        loading = false
        loadingMore = false
    }
}

// MARK: - 歌单总览

struct PlaylistsView: View {
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState

    @State private var playlists: [Playlist] = LibraryStore.playlists()
    @State private var biliFolders: [FavoriteFolder] = []
    @State private var creating = false
    @State private var newName = ""
    @State private var newDescription = ""
    @State private var importing = false
    @State private var exportDocument: PlaylistDocument?
    @State private var showingExporter = false
    @State private var message: String?
    @EnvironmentObject private var auth: AuthController

    private let columns = [GridItem(.adaptive(minimum: 200, maximum: 280), spacing: 18)]

    var body: some View {
        PageShell {
            MusicHero(
                eyebrow: "Your Library",
                title: "所有歌单",
                subtitle: "本地歌单与 B站收藏夹合并呈现，播放与整理都保持同一种节奏。",
                image: playlists.first?.coverUrl,
                tone: .pink,
                action: AnyView(
                    HStack(spacing: 10) {
                        ActionButton(title: "新建歌单", systemImage: "plus") { creating = true }
                        ActionButton(title: "导入", systemImage: "square.and.arrow.down", tone: .subtle) {
                            importing = true
                        }
                        ActionButton(title: "导出", systemImage: "square.and.arrow.up", tone: .subtle) {
                            exportDocument = PlaylistDocument(export: LibraryStore.exportPlaylists())
                            showingExporter = true
                        }
                        .disabled(playlists.isEmpty)
                    }
                )
            )

            if playlists.isEmpty && biliFolders.isEmpty {
                EmptyStateView(
                    systemImage: "music.note.list",
                    title: "还没有歌单",
                    message: "新建一个歌单，把喜欢的 B站音乐整理成自己的资料库。"
                )
            } else {
                if !playlists.isEmpty {
                    MusicSection(title: "我的歌单", systemImage: "music.note.list") {
                        LazyVGrid(columns: columns, spacing: 18) {
                            ForEach(playlists) { playlist in
                                NavigationLink {
                                    PlaylistDetailView(playlistID: playlist.id)
                                        .environmentObject(player)
                                        .environmentObject(app)
                                        .environmentObject(auth)
                                } label: {
                                    PlaylistCard(playlist: playlist)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }

                if !biliFolders.isEmpty {
                    MusicSection(title: "B站收藏夹", systemImage: "cloud.fill") {
                        LazyVGrid(columns: columns, spacing: 18) {
                            ForEach(biliFolders) { folder in
                                NavigationLink {
                                    FavoriteFolderView(folder: folder)
                                        .environmentObject(player)
                                        .environmentObject(app)
                                } label: {
                                    FolderCard(folder: folder)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
            }
        }
        .task { await loadFolders() }
        .onReceive(NotificationCenter.default.publisher(for: .biliPlaylistsChanged)) { _ in
            playlists = LibraryStore.playlists()
        }
        .sheet(isPresented: $creating) {
            CreatePlaylistSheet(name: $newName, description: $newDescription) {
                let playlist = LibraryStore.createPlaylist(name: newName, description: newDescription)
                newName = ""
                newDescription = ""
                creating = false
                playlists = LibraryStore.playlists()
                app.selectedPlaylistID = playlist.id
            }
        }
        .fileImporter(
            isPresented: $importing,
            allowedContentTypes: [.json],
            allowsMultipleSelection: false
        ) { result in
            handleImport(result)
        }
        .fileExporter(
            isPresented: $showingExporter,
            document: exportDocument,
            contentType: .json,
            defaultFilename: "BiliMusic-Playlists"
        ) { _ in }
        .alert("提示", isPresented: Binding(
            get: { message != nil },
            set: { if !$0 { message = nil } }
        )) {
            Button("好", role: .cancel) { message = nil }
        } message: {
            Text(message ?? "")
        }
    }

    private func loadFolders() async {
        guard auth.isLoggedIn else { biliFolders = []; return }
        biliFolders = (try? await BiliFavoriteAPI.folders(mid: BiliSession.shared.currentUser.mid)) ?? []
    }

    private func handleImport(_ result: Result<[URL], Error>) {
        switch result {
        case .success(let urls):
            guard let url = urls.first else { return }
            let accessing = url.startAccessingSecurityScopedResource()
            defer { if accessing { url.stopAccessingSecurityScopedResource() } }
            do {
                let data = try Data(contentsOf: url)
                let outcome = try LibraryStore.importPlaylists(from: data)
                playlists = LibraryStore.playlists()
                message = "已导入 \(outcome.imported) 个歌单，跳过 \(outcome.skipped) 个。"
            } catch {
                message = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            }
        case .failure(let error):
            message = error.localizedDescription
        }
    }
}

struct PlaylistCard: View {
    let playlist: Playlist
    @State private var hovering = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ZStack(alignment: .topTrailing) {
                ArtworkView(
                    url: playlist.coverUrl.isEmpty ? (playlist.tracks.first?.coverUrl ?? "") : playlist.coverUrl,
                    size: 190,
                    cornerRadius: 12
                )
                .frame(maxWidth: .infinity)
                Text("\(playlist.tracks.count) 首")
                    .font(.system(size: 10, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(.black.opacity(0.4), in: .capsule)
                    .padding(8)
            }
            Text(playlist.name)
                .font(.system(size: 14, weight: .semibold))
                .lineLimit(1)
            Text(playlist.description.isEmpty ? "本地歌单" : playlist.description)
                .font(.system(size: 11.5))
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
        .offset(y: hovering ? -3 : 0)
        .animation(Motion.snappy, value: hovering)
        .onHover { hovering = $0 }
    }
}

struct FolderCard: View {
    let folder: FavoriteFolder

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ZStack(alignment: .topTrailing) {
                ArtworkView(url: folder.coverUrl, size: 190, cornerRadius: 12)
                    .frame(maxWidth: .infinity)
                Text("\(folder.mediaCount) 个")
                    .font(.system(size: 10, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(.black.opacity(0.4), in: .capsule)
                    .padding(8)
            }
            Text(folder.title)
                .font(.system(size: 14, weight: .semibold))
                .lineLimit(1)
            Text(folder.description.isEmpty ? "B站收藏夹" : folder.description)
                .font(.system(size: 11.5))
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
    }
}

struct CreatePlaylistSheet: View {
    @Binding var name: String
    @Binding var description: String
    let onCreate: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Text("新建歌单")
                .font(.system(size: 20, weight: .bold))
            VStack(alignment: .leading, spacing: 6) {
                Text("名称").font(.system(size: 12, weight: .medium)).foregroundStyle(.secondary)
                TextField("例如：深夜循环", text: $name)
                    .textFieldStyle(.roundedBorder)
            }
            VStack(alignment: .leading, spacing: 6) {
                Text("描述").font(.system(size: 12, weight: .medium)).foregroundStyle(.secondary)
                TextField("可选", text: $description)
                    .textFieldStyle(.roundedBorder)
            }
            HStack {
                Spacer()
                Button("取消") { dismiss() }
                Button("创建") { onCreate() }
                    .buttonStyle(.borderedProminent)
                    .tint(BiliTheme.primary)
                    .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
        .padding(24)
        .frame(width: 400)
    }
}

/// 歌单 JSON 导出文档。
struct PlaylistDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    let data: Data

    init(export: LibraryStore.PlaylistExport) {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        data = (try? encoder.encode(export)) ?? Data()
    }

    init(configuration: ReadConfiguration) throws {
        data = configuration.file.regularFileContents ?? Data()
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}
