import SwiftUI

/// 本地歌单详情：播放全部、批量选择、移出、删除、导入 B站收藏夹。
struct PlaylistDetailView: View {
    let playlistID: String
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var auth: AuthController
    @Environment(\.dismiss) private var dismiss

    @State private var playlist: Playlist?
    @State private var editing = false
    @State private var selection = Set<String>()
    @State private var importingFolder = false
    @State private var folders: [FavoriteFolder] = []
    @State private var confirmingDelete = false

    var body: some View {
        PageShell(maxWidth: 980) {
            if let playlist {
                header(playlist)
                if playlist.tracks.isEmpty {
                    EmptyStateView(
                        systemImage: "music.note.list",
                        title: "歌单是空的",
                        message: "在歌曲旁点击「加入歌单」，或从 B站收藏夹批量导入。"
                    )
                } else {
                    trackList(playlist)
                }
            } else {
                EmptyStateView(systemImage: "questionmark.folder", title: "歌单不存在", message: "它可能已被删除。")
            }
        }
        .navigationTitle(playlist?.name ?? "歌单")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button("从 B站收藏夹导入", systemImage: "square.and.arrow.down") {
                        importingFolder = true
                        Task { await loadFolders() }
                    }
                    if auth.isLoggedIn {
                        Button("删除歌单", systemImage: "trash", role: .destructive) {
                            confirmingDelete = true
                        }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
            }
        }
        .sheet(isPresented: $importingFolder) {
            FavoriteFolderPicker(folders: folders) { folder in
                importingFolder = false
                Task { await importFolder(folder) }
            }
        }
        .confirmationDialog("删除这个歌单？", isPresented: $confirmingDelete, titleVisibility: .visible) {
            Button("删除", role: .destructive) {
                LibraryStore.deletePlaylist(id: playlistID)
                dismiss()
            }
        } message: {
            Text("歌单内的曲目不会从「我喜欢」或 B站收藏夹中删除。")
        }
        .onAppear { reload() }
        .onReceive(NotificationCenter.default.publisher(for: .biliPlaylistsChanged)) { _ in
            reload()
        }
    }

    @ViewBuilder
    private func header(_ playlist: Playlist) -> some View {
        HStack(alignment: .bottom, spacing: 20) {
            ArtworkView(
                url: playlist.coverUrl.isEmpty ? (playlist.tracks.first?.coverUrl ?? "") : playlist.coverUrl,
                size: 170,
                cornerRadius: 16
            )
            VStack(alignment: .leading, spacing: 8) {
                Text("歌单")
                    .font(.system(size: 11, weight: .bold))
                    .tracking(1.4)
                    .foregroundStyle(.secondary)
                Text(playlist.name)
                    .font(.system(size: 32, weight: .heavy, design: .rounded))
                    .lineLimit(2)
                if !playlist.description.isEmpty {
                    Text(playlist.description)
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
                Text("\(playlist.tracks.count) 首歌曲")
                    .font(.system(size: 12))
                    .foregroundStyle(.tertiary)

                HStack(spacing: 10) {
                    ActionButton(
                        title: "播放全部",
                        systemImage: "play.fill",
                        disabled: playlist.tracks.isEmpty
                    ) {
                        player.playAll(playlist.tracks)
                    }
                    ActionButton(
                        title: editing ? "完成" : "选择",
                        systemImage: editing ? "checkmark" : "checkmark.circle",
                        tone: .subtle
                    ) {
                        editing.toggle()
                        selection.removeAll()
                    }
                    .disabled(playlist.tracks.isEmpty)

                    if editing && !selection.isEmpty {
                        ActionButton(title: "移出 \(selection.count) 首", systemImage: "minus.circle", tone: .danger) {
                            _ = LibraryStore.removeTracks(Array(selection), fromPlaylist: playlistID)
                            selection.removeAll()
                            editing = false
                            reload()
                        }
                    }
                }
                .padding(.top, 4)
            }
            Spacer(minLength: 0)
        }
    }

    @ViewBuilder
    private func trackList(_ playlist: Playlist) -> some View {
        MusicSection(title: "曲目", systemImage: "music.note") {
            VStack(spacing: 1) {
                ForEach(Array(playlist.tracks.enumerated()), id: \.element.id) { index, track in
                    HStack(spacing: 8) {
                        if editing {
                            Button {
                                if selection.contains(track.id) { selection.remove(track.id) }
                                else { selection.insert(track.id) }
                            } label: {
                                Image(systemName: selection.contains(track.id) ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(selection.contains(track.id) ? BiliTheme.primary : .secondary)
                            }
                            .buttonStyle(.plain)
                            .padding(.leading, 8)
                        }
                        TrackRow(
                            track: track,
                            index: index + 1,
                            isCurrent: player.currentTrack?.id == track.id,
                            isPlaying: player.isPlaying,
                            trailing: {
                                HStack(spacing: 4) {
                                    Menu {
                                        Button("下一首播放", systemImage: "text.line.first.and.arrowtriangle.forward") {
                                            player.playNext(track)
                                        }
                                        Button("加入队列", systemImage: "text.badge.plus") {
                                            player.addToQueue(track)
                                        }
                                        Divider()
                                        Button("从歌单移出", systemImage: "minus.circle", role: .destructive) {
                                            _ = LibraryStore.removeTracks([track.id], fromPlaylist: playlistID)
                                            reload()
                                        }
                                    } label: {
                                        Image(systemName: "ellipsis")
                                            .foregroundStyle(.secondary)
                                            .frame(width: 28, height: 28)
                                    }
                                    .menuStyle(.borderlessButton)
                                    .menuIndicator(.hidden)
                                    .frame(width: 28)
                                }
                            },
                            onPlay: { player.playNow(track) }
                        )
                    }
                }
            }
        }
    }

    private func reload() {
        playlist = LibraryStore.playlist(id: playlistID)
    }

    private func loadFolders() async {
        guard auth.isLoggedIn else { folders = []; return }
        folders = (try? await BiliFavoriteAPI.folders(mid: BiliSession.shared.currentUser.mid)) ?? []
    }

    private func importFolder(_ folder: FavoriteFolder) async {
        do {
            let result = try await BiliFavoriteAPI.folderTracks(mediaID: folder.id, page: 1, pageSize: 40)
            _ = LibraryStore.addTracks(result.tracks, toPlaylist: playlistID)
            reload()
            app.showToast("已导入 \(result.tracks.count) 首到歌单")
        } catch {
            app.showToast((error as? LocalizedError)?.errorDescription ?? "导入失败")
        }
    }
}

/// B站收藏夹详情：可播放全部，也可把单曲加入本地歌单。
struct FavoriteFolderView: View {
    let folder: FavoriteFolder
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState

    @State private var tracks: [Track] = []
    @State private var loading = true
    @State private var error: String?
    @State private var hasMore = false
    @State private var page = 1
    @State private var targetPlaylistID: String?

    var body: some View {
        PageShell(maxWidth: 980) {
            HStack(alignment: .bottom, spacing: 20) {
                ArtworkView(url: folder.coverUrl, size: 170, cornerRadius: 16)
                VStack(alignment: .leading, spacing: 8) {
                    Text("B站收藏夹")
                        .font(.system(size: 11, weight: .bold))
                        .tracking(1.4)
                        .foregroundStyle(.secondary)
                    Text(folder.title)
                        .font(.system(size: 30, weight: .heavy, design: .rounded))
                    Text(folder.description.isEmpty ? "\(folder.mediaCount) 个内容" : folder.description)
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                    ActionButton(title: "播放全部", systemImage: "play.fill", disabled: tracks.isEmpty) {
                        player.playAll(tracks)
                    }
                    .padding(.top, 4)
                }
                Spacer(minLength: 0)
            }

            if loading {
                LoadingState(label: "正在读取收藏夹")
            } else if let error {
                ErrorState(message: error) { Task { await load(reset: true) } }
            } else if tracks.isEmpty {
                EmptyStateView(systemImage: "cloud", title: "收藏夹是空的", message: "在 B站收藏视频后，这里会出现。")
            } else {
                MusicSection(title: "收藏内容", systemImage: "cloud.fill") {
                    VStack(spacing: 1) {
                        ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                            TrackRow(
                                track: track,
                                index: index + 1,
                                isCurrent: player.currentTrack?.id == track.id,
                                isPlaying: player.isPlaying,
                                trailing: {
                                    Menu {
                                        Button("下一首播放", systemImage: "text.line.first.and.arrowtriangle.forward") {
                                            player.playNext(track)
                                        }
                                        Button("加入队列", systemImage: "text.badge.plus") {
                                            player.addToQueue(track)
                                        }
                                        Divider()
                                        let playlists = LibraryStore.playlists()
                                        if playlists.isEmpty {
                                            Text("还没有本地歌单")
                                        } else {
                                            Menu("加入歌单") {
                                                ForEach(playlists) { playlist in
                                                    Button(playlist.name) {
                                                        LibraryStore.addTrack(track, toPlaylist: playlist.id)
                                                        app.showToast("已加入「\(playlist.name)」")
                                                    }
                                                }
                                            }
                                        }
                                    } label: {
                                        Image(systemName: "ellipsis")
                                            .foregroundStyle(.secondary)
                                            .frame(width: 28, height: 28)
                                    }
                                    .menuStyle(.borderlessButton)
                                    .menuIndicator(.hidden)
                                    .frame(width: 28)
                                },
                                onPlay: { player.playNow(track) }
                            )
                        }
                    }
                    if hasMore {
                        HStack {
                            Spacer()
                            ActionButton(title: "加载更多", tone: .subtle) {
                                Task { await load(reset: false) }
                            }
                            Spacer()
                        }
                        .padding(.top, 10)
                    }
                }
            }
        }
        .navigationTitle(folder.title)
        .task { if tracks.isEmpty { await load(reset: true) } }
    }

    private func load(reset: Bool) async {
        if reset {
            loading = true
            page = 1
        }
        error = nil
        do {
            let result = try await BiliFavoriteAPI.folderTracks(mediaID: folder.id, page: page, pageSize: 40)
            tracks = reset ? result.tracks : tracks + result.tracks
            hasMore = result.hasMore
            if hasMore { page += 1 }
        } catch {
            self.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
        loading = false
    }
}

/// 从收藏夹导入时的选择器。
struct FavoriteFolderPicker: View {
    let folders: [FavoriteFolder]
    let onPick: (FavoriteFolder) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("选择收藏夹").font(.system(size: 18, weight: .bold))
                Spacer()
                Button("关闭") { dismiss() }
            }
            if folders.isEmpty {
                EmptyStateView(systemImage: "cloud", title: "没有可用收藏夹", message: "请先登录 B站，并确认已创建收藏夹。")
            } else {
                ScrollView {
                    VStack(spacing: 6) {
                        ForEach(folders) { folder in
                            Button {
                                onPick(folder)
                            } label: {
                                HStack(spacing: 12) {
                                    ArtworkView(url: folder.coverUrl, size: 44, cornerRadius: 8, showsShadow: false)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(folder.title).font(.system(size: 13.5, weight: .medium))
                                        Text("\(folder.mediaCount) 个内容")
                                            .font(.system(size: 11))
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Image(systemName: "plus.circle")
                                }
                                .padding(8)
                                .contentShape(.rect)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
        }
        .padding(20)
        .frame(width: 440, height: 420)
    }
}
