import SwiftUI

/// 底部播放栏：封面、信息、进度与控制。macOS 常驻；iOS 由 TabView 底部配件承载。
struct PlayerBar: View {
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var auth: AuthController
    @EnvironmentObject private var sync: SyncController

    @State private var hovering = false
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass

    var body: some View {
        ViewThatFits(in: .horizontal) {
            regularLayout
            compactLayout
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .frame(height: horizontalSizeClass == .compact ? 84 : 74)
        .glassSurface(cornerRadius: 20, interactive: true)
        .padding(.horizontal, 14)
        .padding(.bottom, 10)
        .sheet(isPresented: $app.showingQueue) {
            QueueSheet()
                .environmentObject(player)
                .frame(minWidth: 520, minHeight: 520)
        }
    }

    private var regularLayout: some View {
        HStack(spacing: 14) {
            trackInfo
            Spacer(minLength: 10)
            centerControls
            Spacer(minLength: 10)
            rightControls
        }
        .frame(minWidth: 900)
    }

    private var compactLayout: some View {
        HStack(spacing: 10) {
            compactTrackInfo

            Button { player.previous() } label: {
                Image(systemName: "backward.fill").font(.system(size: 13))
            }
            .buttonStyle(.plain)

            Button { player.togglePlay() } label: {
                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                    .font(.system(size: 14, weight: .bold))
                    .frame(width: 30, height: 30)
            }
            .buttonStyle(.plain)

            Button { player.next() } label: {
                Image(systemName: "forward.fill").font(.system(size: 13))
            }
            .buttonStyle(.plain)

            Spacer(minLength: 4)

            Button { app.showingQueue = true } label: {
                Image(systemName: "list.bullet").foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)

            Button { app.showingNowPlaying = true } label: {
                Image(systemName: "arrow.up.left.and.arrow.down.right")
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
        }
        .frame(minWidth: 0, maxWidth: .infinity)
    }

    private var compactTrackInfo: some View {
        Button {
            if player.currentTrack != nil { app.showingNowPlaying = true }
        } label: {
            HStack(spacing: 9) {
                if let track = player.currentTrack {
                    ArtworkView(url: track.coverUrl, size: 40, cornerRadius: 8, showsShadow: false)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(track.title)
                            .font(.system(size: 12.5, weight: .semibold))
                            .lineLimit(1)
                        Text(track.artist)
                            .font(.system(size: 10.5))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            }
            .frame(minWidth: 0, maxWidth: 240, alignment: .leading)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    private var trackInfo: some View {
        Button {
            if player.currentTrack != nil { app.showingNowPlaying = true }
        } label: {
            HStack(spacing: 10) {
                if let track = player.currentTrack {
                    ArtworkView(url: track.coverUrl, size: 46, cornerRadius: 9)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(track.title)
                            .font(.system(size: 13, weight: .semibold))
                            .lineLimit(1)
                        Text(track.artist)
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    .frame(maxWidth: 190, alignment: .leading)
                } else {
                    RoundedRectangle(cornerRadius: 9)
                        .fill(.quaternary)
                        .frame(width: 46, height: 46)
                        .overlay {
                            Image(systemName: "music.note")
                                .foregroundStyle(.secondary)
                        }
                    VStack(alignment: .leading, spacing: 2) {
                        Text("未在播放")
                            .font(.system(size: 13, weight: .semibold))
                        Text("选择一首歌开始")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: 190, alignment: .leading)
                }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .frame(minWidth: 230, alignment: .leading)
    }

    private var centerControls: some View {
        VStack(spacing: 3) {
            HStack(spacing: 18) {
                Button { player.toggleShuffled() } label: {
                    Image(systemName: "shuffle")
                        .foregroundStyle(player.isShuffled ? BiliTheme.primary : .secondary)
                }
                .buttonStyle(.plain)
                .help("随机播放")

                Button { player.previous() } label: {
                    Image(systemName: "backward.fill").font(.system(size: 14))
                }
                .buttonStyle(.plain)
                .help("上一首")

                Button { player.togglePlay() } label: {
                    ZStack {
                        Circle()
                            .fill(Color.primary)
                            .frame(width: 32, height: 32)
                        if player.isLoadingAudio {
                            ProgressView()
                                .controlSize(.small)
                                .tint(Color(white: 0.05))
                        } else {
                            Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                .font(.system(size: 13, weight: .bold))
                                .foregroundStyle(Color(white: 0.05))
                                .offset(x: player.isPlaying ? 0 : 1)
                        }
                    }
                }
                .buttonStyle(.plain)
                .disabled(player.currentTrack == nil)

                Button { player.next() } label: {
                    Image(systemName: "forward.fill").font(.system(size: 14))
                }
                .buttonStyle(.plain)
                .help("下一首")

                Button { player.cycleRepeatMode() } label: {
                    Image(systemName: player.repeatMode == .one ? "repeat.1" : "repeat")
                        .foregroundStyle(player.repeatMode == .none ? .secondary : BiliTheme.primary)
                }
                .buttonStyle(.plain)
                .help("循环模式")
            }
            .font(.system(size: 13, weight: .medium))

            HStack(spacing: 7) {
                Text(player.progress.trackTimecode)
                    .frame(width: 38, alignment: .trailing)
                Slider(
                    value: Binding(
                        get: { player.progress },
                        set: { player.seek(to: $0) }
                    ),
                    in: 0...max(player.duration, 1)
                )
                .tint(BiliTheme.primary)
                .disabled(player.duration <= 0)
                Text(player.duration.trackTimecode)
                    .frame(width: 38, alignment: .leading)
            }
            .font(.system(size: 9.5, weight: .medium).monospacedDigit())
            .foregroundStyle(.secondary)
            .frame(maxWidth: 380)
        }
    }

    private var rightControls: some View {
        HStack(spacing: 8) {
            Button { player.toggleLikeCurrent() } label: {
                Image(systemName: player.currentTrackIsFavorite ? "heart.fill" : "heart")
                    .foregroundStyle(player.currentTrackIsFavorite ? BiliTheme.primary : .secondary)
            }
            .buttonStyle(.plain)
            .disabled(player.currentTrack == nil)
            .help("喜欢")

            Button {
                player.downloadCurrentTrack()
            } label: {
                if player.currentTrackIsDownloaded {
                    Image(systemName: "arrow.down.circle.fill")
                        .foregroundStyle(BiliTheme.primary)
                } else {
                    Image(systemName: "arrow.down.circle")
                        .foregroundStyle(.secondary)
                }
            }
            .buttonStyle(.plain)
            .disabled(player.currentTrack == nil || player.downloads.isDownloading)
            .help(player.currentTrackIsDownloaded ? "已下载到本地" : "下载到本地")

            Button { app.showingAddToPlaylist = true } label: {
                Image(systemName: "text.badge.plus")
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .disabled(player.currentTrack == nil)
            .help("加入歌单")

            Button { app.showingQueue = true } label: {
                Image(systemName: "list.bullet")
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .help("播放队列")

            HStack(spacing: 5) {
                Button {
                    player.engine.isMuted.toggle()
                } label: {
                    Image(systemName: player.engine.isMuted ? "speaker.slash.fill" : "speaker.fill")
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)

                Slider(
                    value: Binding(
                        get: { player.engine.isMuted ? 0 : player.engine.volume },
                        set: {
                            player.engine.volume = $0
                            player.engine.isMuted = $0 == 0
                        }
                    ),
                    in: 0...1
                )
                .tint(.secondary)
                .frame(width: 70)
            }

            Button { app.showingNowPlaying = true } label: {
                Image(systemName: "arrow.up.left.and.arrow.down.right")
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .disabled(player.currentTrack == nil)
            .help("打开播放页")
        }
        .font(.system(size: 13))
        .frame(minWidth: 230, alignment: .trailing)
    }
}

/// 加入歌单弹窗。
struct AddToPlaylistSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState
    @State private var playlists: [Playlist] = LibraryStore.playlists()
    @State private var creating = false
    @State private var newName = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("加入歌单").font(.system(size: 17, weight: .bold))
                Spacer()
                Button("关闭") { dismiss() }
            }

            if let track = player.currentTrack {
                HStack(spacing: 10) {
                    ArtworkView(url: track.coverUrl, size: 42, cornerRadius: 8, showsShadow: false)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(track.title).font(.system(size: 13, weight: .medium)).lineLimit(1)
                        Text(track.artist).font(.system(size: 11)).foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                .padding(10)
                .background(.quaternary.opacity(0.4), in: .rect(cornerRadius: 10))
            }

            if playlists.isEmpty {
                Text("还没有本地歌单，先新建一个。")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            } else {
                ScrollView {
                    VStack(spacing: 4) {
                        ForEach(playlists) { playlist in
                            Button {
                                guard let track = player.currentTrack else { return }
                                LibraryStore.addTrack(track, toPlaylist: playlist.id)
                                app.showToast("已加入「\(playlist.name)」")
                                dismiss()
                            } label: {
                                HStack {
                                    Image(systemName: "music.note.list")
                                        .foregroundStyle(BiliTheme.primary)
                                    Text(playlist.name)
                                        .font(.system(size: 13))
                                    Spacer()
                                    Text("\(playlist.tracks.count)")
                                        .font(.system(size: 11))
                                        .foregroundStyle(.secondary)
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 8)
                                .contentShape(.rect)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
                .frame(maxHeight: 220)
            }

            Divider().opacity(0.4)

            if creating {
                HStack(spacing: 8) {
                    TextField("歌单名称", text: $newName)
                        .textFieldStyle(.roundedBorder)
                    Button("创建") {
                        let playlist = LibraryStore.createPlaylist(name: newName)
                        newName = ""
                        creating = false
                        playlists = LibraryStore.playlists()
                        if let track = player.currentTrack {
                            LibraryStore.addTrack(track, toPlaylist: playlist.id)
                            app.showToast("已加入「\(playlist.name)」")
                            dismiss()
                        }
                    }
                    .disabled(newName.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            } else {
                Button {
                    creating = true
                } label: {
                    Label("新建歌单", systemImage: "plus")
                        .font(.system(size: 12.5))
                }
                .buttonStyle(.plain)
                .foregroundStyle(BiliTheme.primary)
            }
        }
        .padding(20)
        .frame(width: 380)
        .onAppear { playlists = LibraryStore.playlists() }
    }
}
