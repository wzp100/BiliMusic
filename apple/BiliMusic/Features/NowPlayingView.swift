import SwiftUI

/// 沉浸播放页：大封面、同步歌词、队列与评论。
struct NowPlayingView: View {
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState
    @Environment(\.dismiss) private var dismiss
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass

    @State private var lyrics: LyricResult?
    @State private var lyricStatus: LyricStatus = .idle
    @State private var showQueue = false
    @State private var showComments = false
    @State private var showSubtitlePicker = false
    @State private var subtitleOptions: [OfficialSubtitleOption] = []
    @State private var candidateSheet = false

    private enum NowPlayingMode {
        case cover, lyrics
    }

    @State private var mode: NowPlayingMode = .cover

    private var track: Track? { player.currentTrack }

    var body: some View {
        GeometryReader { proxy in
            let isCompact = horizontalSizeClass == .compact || proxy.size.width < 780
            if let track {
                ZStack {
                    background
                    Group {
                        if isCompact {
                            compactLayout(track, size: proxy.size)
                        } else {
                            regularLayout(track, size: proxy.size)
                        }
                    }
                }
                    .padding(.horizontal, 26)
                    .padding(.vertical, 30)
            } else {
                ZStack {
                    background
                    EmptyStateView(systemImage: "music.note", title: "未在播放", message: "从发现页选择一首歌开始。")
                }
            }
        }
        .overlay(alignment: .top) {
            topBar.padding(18)
        }
        .safeAreaPadding(.top)
        .safeAreaPadding(.horizontal)
        .onAppear { loadLyrics() }
        .onChange(of: player.currentTrack?.id) { _, _ in loadLyrics() }
    }

    // MARK: - 布局

    private var background: some View {
        ZStack {
            Color.black.opacity(0.94)
            if let cover = track?.coverUrl, let url = URL(string: cover) {
                GeometryReader { proxy in
                    AsyncImage(url: url) { phase in
                        if let image = phase.image {
                            image.resizable().scaledToFill()
                        } else {
                            Color.black
                        }
                    }
                    .frame(width: proxy.size.width, height: proxy.size.height)
                    .clipped()
                }
                .blur(radius: 60)
                .opacity(0.55)
            }
            LinearGradient(
                colors: [.black.opacity(0.35), .black.opacity(0.8)],
                startPoint: .top,
                endPoint: .bottom
            )
        }
        .ignoresSafeArea()
    }

    private var topBar: some View {
        HStack(spacing: 10) {
            Button {
                dismiss()
            } label: {
                Image(systemName: "chevron.down")
                    .font(.system(size: 15, weight: .semibold))
                    .frame(width: 34, height: 34)
            }
            .buttonStyle(.plain)
            .glassSurface(cornerRadius: 17, interactive: true)
            .accessibilityIdentifier("nowPlaying.close")
            .accessibilityLabel("关闭播放页")

            Spacer()

            if track != nil {
                HStack(spacing: 8) {
                    topButton("text.alignleft", active: mode == .lyrics) {
                        withAnimation(Motion.snappy) {
                            mode = mode == .lyrics ? .cover : .lyrics
                        }
                    }
                    .accessibilityIdentifier("nowPlaying.lyrics")
                    .accessibilityLabel("切换歌词")
                    topButton("list.bullet", active: showQueue) { showQueue.toggle() }
                        .accessibilityIdentifier("nowPlaying.queue")
                    topButton("bubble.left.and.bubble.right", active: showComments) { showComments.toggle() }
                    topButton("captions.bubble") { openSubtitlePicker() }
                }
            }
        }
        .foregroundStyle(.white)
    }

    private func topButton(_ symbol: String, active: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(active ? BiliTheme.primary : .white)
                .frame(width: 34, height: 34)
        }
        .buttonStyle(.plain)
        .glassSurface(cornerRadius: 17, interactive: true)
    }

    private func regularLayout(_ track: Track, size: CGSize) -> some View {
        HStack(spacing: 34) {
            VStack(spacing: 20) {
                Spacer(minLength: 0)
                ArtworkView(
                    url: track.coverUrl,
                    size: max(120, min(
                        BiliTheme.artworkMaxSide,
                        max(size.height - 240, 0),
                        max(size.width * 0.36, 0)
                    )),
                    cornerRadius: 18
                )
                transport(track)
                Spacer(minLength: 0)
            }
            .frame(width: min(size.width * 0.42, 430))

            if showQueue {
                queuePanel
                    .frame(maxWidth: 340)
                    .transition(.move(edge: .trailing).combined(with: .opacity))
            } else {
                lyricsPanel
                    .frame(maxWidth: .infinity)
                    .opacity(mode == .lyrics ? 1 : 0)
                    .allowsHitTesting(mode == .lyrics)
            }
        }
        .padding(.top, 54)
        .sheet(isPresented: $showComments) {
            CommentsSheet(track: track)
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 480)
                #endif
        }
        .sheet(isPresented: $showSubtitlePicker) {
            SubtitlePicker(options: subtitleOptions) { option in
                showSubtitlePicker = false
                Task { await chooseSubtitle(option) }
            }
            .frame(width: 380, height: 300)
        }
    }

    private func compactLayout(_ track: Track, size: CGSize) -> some View {
        VStack(spacing: 16) {
            if mode == .cover {
                ArtworkView(
                    url: track.coverUrl,
                    size: max(120, min(
                        max(size.width - 132, 0),
                        250,
                        max(size.height - 390, 140)
                    )),
                    cornerRadius: 24
                )
                .transition(.scale(scale: 0.96).combined(with: .opacity))
            } else {
                lyricsPanel
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .transition(.opacity)
            }

            VStack(spacing: 4) {
                Text(track.title)
                    .font(.system(size: mode == .cover ? 21 : 18, weight: .bold))
                    .foregroundStyle(.white)
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
                Text(track.artist)
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(.white.opacity(0.7))
            }
            transport(track)
                .frame(maxWidth: 380)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(.horizontal, 24)
        .padding(.top, 10)
        .padding(.bottom, 16)
        .animation(Motion.snappy, value: mode)
        .sheet(isPresented: $showQueue) {
            QueueSheet()
                .environmentObject(player)
                #if os(macOS)
                .frame(minWidth: 480, minHeight: 520)
                #endif
        }
        .sheet(isPresented: $showComments) {
            CommentsSheet(track: track)
                #if os(macOS)
                .frame(minWidth: 480, minHeight: 480)
                #endif
        }
    }

    // MARK: - 传输控制

    private func transport(_ track: Track) -> some View {
        VStack(spacing: 10) {
            VStack(spacing: 5) {
                Slider(
                    value: Binding(
                        get: { player.progress },
                        set: { player.seek(to: $0) }
                    ),
                    in: 0...max(player.duration, 1)
                )
                .tint(.white)
                .controlSize(.extraLarge)
                .disabled(player.duration <= 0)
                .accessibilityIdentifier("nowPlaying.progress")

                HStack {
                    Text(player.progress.trackTimecode)
                    Spacer()
                    Text("-\(max(player.duration - player.progress, 0).trackTimecode)")
                }
                .font(.system(size: 10.5, weight: .medium).monospacedDigit())
                .foregroundStyle(.white.opacity(0.6))
            }
            .frame(maxWidth: 360)

            HStack(spacing: 22) {
                Button { player.toggleShuffled() } label: {
                    Image(systemName: "shuffle")
                        .foregroundStyle(player.isShuffled ? BiliTheme.primary : .white)
                }
                .buttonStyle(.plain)

                Button { player.previous() } label: {
                    Image(systemName: "backward.fill").font(.system(size: 20))
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("nowPlaying.previous")
                .accessibilityLabel("上一首")

                Button { player.togglePlay() } label: {
                    ZStack {
                        Circle()
                            .fill(.white)
                            .frame(width: 58, height: 58)
                        if player.isLoadingAudio {
                            ProgressView().tint(.black)
                        } else {
                            Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                .font(.system(size: 22, weight: .bold))
                                .foregroundStyle(.black)
                                .offset(x: player.isPlaying ? 0 : 1.5)
                        }
                    }
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("nowPlaying.play")
                .accessibilityLabel(player.isPlaying ? "暂停" : "播放")

                Button { player.next() } label: {
                    Image(systemName: "forward.fill").font(.system(size: 20))
                }
                .buttonStyle(.plain)

                Button { player.cycleRepeatMode() } label: {
                    Image(systemName: repeatSymbol)
                        .foregroundStyle(player.repeatMode == .none ? .white : BiliTheme.primary)
                }
                .buttonStyle(.plain)
            }
            .frame(maxWidth: 340)
            .font(.system(size: 15, weight: .medium))
            .foregroundStyle(.white)
            .padding(.horizontal, 4)

            HStack(spacing: 10) {
                Button { player.toggleLikeCurrent() } label: {
                    Image(systemName: player.currentTrackIsFavorite ? "heart.fill" : "heart")
                        .foregroundStyle(player.currentTrackIsFavorite ? BiliTheme.primary : .white.opacity(0.8))
                        .frame(width: 24, height: 24)
                }
                .buttonStyle(.plain)

                HStack(spacing: 8) {
                    Image(systemName: player.engine.isMuted ? "speaker.slash.fill" : "speaker.fill")
                        .font(.system(size: 11))
                        .frame(width: 16)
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
                    .tint(.white.opacity(0.8))
                    .frame(maxWidth: .infinity)
                }

                Spacer()

                if let bvid = track.bvid.nonEmpty, let url = URL(string: "https://www.bilibili.com/video/\(bvid)") {
                    Link(destination: url) {
                        Image(systemName: "arrow.up.right.square")
                            .foregroundStyle(.white.opacity(0.8))
                            .frame(width: 24, height: 24)
                    }
                }
            }
            .frame(maxWidth: 380)
            .font(.system(size: 14))

            if let output = player.engine.outputDescription {
                Text(output)
                    .font(.system(size: 10.5, weight: .medium))
                    .foregroundStyle(.white.opacity(0.55))
                    .lineLimit(1)
            }

            if let error = player.engine.lastError, !error.isEmpty {
                Text(error)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.orange)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
            }
        }
        .frame(maxWidth: .infinity)
    }

    private var repeatSymbol: String {
        switch player.repeatMode {
        case .none: "repeat"
        case .all: "repeat"
        case .one: "repeat.1"
        }
    }

    // MARK: - 歌词

    private var lyricsPanel: some View {
        VStack(alignment: .leading, spacing: 10) {
            if horizontalSizeClass != .compact {
                HStack {
                    Text("歌词")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(.white.opacity(0.6))
                    Spacer()
                    if let lyrics, !lyrics.trackName.isEmpty {
                        Text("\(lyrics.trackName) · \(lyrics.artistName)")
                            .font(.system(size: 11))
                            .foregroundStyle(.white.opacity(0.45))
                            .lineLimit(1)
                    }
                }
            }

            switch lyricStatus {
            case .loading:
                Spacer()
                ProgressView().tint(.white).frame(maxWidth: .infinity)
                Spacer()
            case .empty:
                Spacer()
                VStack(spacing: 10) {
                    Text("暂时没有匹配到歌词")
                        .font(.system(size: 13))
                        .foregroundStyle(.white.opacity(0.6))
                    Button("手动搜索歌词") { candidateSheet = true }
                        .buttonStyle(.borderedProminent)
                        .tint(BiliTheme.primary)
                    Button("重试") { loadLyrics() }
                        .buttonStyle(.plain)
                        .font(.system(size: 12))
                        .foregroundStyle(.white.opacity(0.7))
                }
                .frame(maxWidth: .infinity)
                Spacer()
            default:
                if let lyrics {
                    SyncedLyricsView(
                        lines: lyrics.lines,
                        currentTime: player.progress,
                        synced: lyrics.synced,
                        selectedLineID: player.currentTrack?.id
                    ) { time in
                        player.seek(to: time)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    if !lyrics.synced {
                        Text("该版本没有逐行时间轴")
                            .font(.system(size: 11))
                            .foregroundStyle(.white.opacity(0.5))
                            .frame(maxWidth: .infinity)
                    }
                } else {
                    Spacer()
                }
            }
        }
        .clipped()
        .sheet(isPresented: $candidateSheet) {
            LyricSearchSheet(track: player.currentTrack) { result in
                lyrics = result
                lyricStatus = result?.synced == true ? .ok : .unsynced
                candidateSheet = false
            }
            #if os(macOS)
            .frame(minWidth: 460, minHeight: 420)
            #endif
        }
    }

    // MARK: - 队列

    private var queuePanel: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("播放队列")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.white.opacity(0.6))
                Spacer()
                Text("\(player.queue.count) 首")
                    .font(.system(size: 11))
                    .foregroundStyle(.white.opacity(0.45))
            }
            ScrollView {
                VStack(spacing: 2) {
                    ForEach(Array(player.queue.enumerated()), id: \.element.id) { index, item in
                        Button {
                            player.playFromQueue(at: index)
                        } label: {
                            HStack(spacing: 10) {
                                ArtworkView(url: item.coverUrl, size: 34, cornerRadius: 6, showsShadow: false)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(item.title)
                                        .font(.system(size: 12.5, weight: index == player.currentIndex ? .semibold : .regular))
                                        .foregroundStyle(index == player.currentIndex ? BiliTheme.primary : .white)
                                        .lineLimit(1)
                                    Text(item.artist)
                                        .font(.system(size: 10.5))
                                        .foregroundStyle(.white.opacity(0.55))
                                        .lineLimit(1)
                                }
                                Spacer()
                                Text(item.duration.trackTimecode)
                                    .font(.system(size: 10).monospacedDigit())
                                    .foregroundStyle(.white.opacity(0.4))
                            }
                            .padding(.horizontal, 8)
                            .padding(.vertical, 6)
                            .contentShape(.rect)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .padding(14)
        .glassSurface(cornerRadius: 18)
    }

    // MARK: - 歌词加载

    private enum LyricStatus {
        case idle, loading, ok, unsynced, empty
    }

    private func loadLyrics() {
        guard let track else { return }
        lyricStatus = .loading
        lyrics = nil
        Task {
            let result = await LyricsService.shared.lyric(for: track)
            guard player.currentTrack?.id == track.id else { return }
            lyrics = result
            lyricStatus = result == nil ? .empty : (result!.synced ? .ok : .unsynced)
        }
    }

    private func openSubtitlePicker() {
        guard let track else { return }
        Task {
            subtitleOptions = await LyricsService.shared.officialSubtitleOptions(for: track)
            if subtitleOptions.isEmpty {
                app.showToast("该视频没有官方字幕")
            } else {
                showSubtitlePicker = true
            }
        }
    }

    private func chooseSubtitle(_ option: OfficialSubtitleOption) async {
        guard let track else { return }
        let result = await LyricsService.shared.chooseOfficialSubtitle(option.id, for: track)
        lyrics = result
        lyricStatus = result == nil ? .empty : .ok
    }
}

/// 逐行滚动歌词。当前行居中放大，用户手动滚动时短暂让出控制权。
struct SyncedLyricsView: View {
    let lines: [LyricLine]
    let currentTime: TimeInterval
    let synced: Bool
    let selectedLineID: String?
    let onSeek: (TimeInterval) -> Void

    @State private var userScrolling = false

    private var activeIndex: Int {
        guard synced else { return -1 }
        var low = 0, high = lines.count - 1, result = -1
        while low <= high {
            let mid = (low + high) / 2
            if lines[mid].time <= currentTime {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    var body: some View {
        GeometryReader { geometry in
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                            let isActive = index == activeIndex
                            Button {
                                if synced { onSeek(line.time) }
                            } label: {
                                Text(line.text)
                                    .font(.system(size: isActive ? 21 : 17, weight: isActive ? .bold : .medium))
                                    .foregroundStyle(isActive ? .white : .white.opacity(0.42))
                                    .multilineTextAlignment(.leading)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .contentShape(.rect)
                            }
                            .buttonStyle(.plain)
                            .id(index)
                            .animation(Motion.snappy, value: isActive)
                        }
                    }
                    .padding(.vertical, max(24, geometry.size.height * 0.38))
                }
                .scrollIndicators(.hidden)
                .mask {
                    LinearGradient(
                        stops: [
                            .init(color: .clear, location: 0),
                            .init(color: .black, location: 0.1),
                            .init(color: .black, location: 0.9),
                            .init(color: .clear, location: 1),
                        ],
                        startPoint: .top,
                        endPoint: .bottom
                    )
                }
                .onAppear {
                    scrollToActiveLine(using: proxy)
                }
                .onChange(of: selectedLineID) { _, _ in
                    userScrolling = false
                    scrollToActiveLine(using: proxy)
                }
                .onChange(of: activeIndex) { _, index in
                    guard synced, index >= 0, !userScrolling else { return }
                    withAnimation(Motion.gentle) {
                        proxy.scrollTo(index, anchor: .center)
                    }
                }
            }
        }
    }

    private func scrollToActiveLine(using proxy: ScrollViewProxy) {
        guard synced, activeIndex >= 0 else { return }
        Task { @MainActor in
            await Task.yield()
            withAnimation(nil) {
                proxy.scrollTo(activeIndex, anchor: .center)
            }
        }
    }
}

// MARK: - 辅助面板

struct CommentsSheet: View {
    let track: Track
    @Environment(\.dismiss) private var dismiss
    @State private var comments: [VideoComment] = []
    @State private var loading = true
    @State private var error: String?
    @State private var total = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("评论").font(.system(size: 18, weight: .bold))
                Spacer()
                Button("关闭") { dismiss() }
            }
            .padding(18)

            Divider().opacity(0.4)

            if loading {
                LoadingState(label: "正在读取评论")
                Spacer()
            } else if let error {
                ErrorState(message: error)
                Spacer()
            } else if comments.isEmpty {
                EmptyStateView(systemImage: "bubble.left", title: "暂无评论", message: "这个视频还没有评论。")
                Spacer()
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        ForEach(comments) { comment in
                            HStack(alignment: .top, spacing: 10) {
                                ArtworkView(url: comment.avatar, size: 30, cornerRadius: 15, showsShadow: false)
                                VStack(alignment: .leading, spacing: 4) {
                                    HStack(spacing: 8) {
                                        Text(comment.author)
                                            .font(.system(size: 12, weight: .semibold))
                                        Text(relativeTime(comment.createdAt))
                                            .font(.system(size: 10))
                                            .foregroundStyle(.tertiary)
                                    }
                                    Text(comment.message)
                                        .font(.system(size: 12.5))
                                        .textSelection(.enabled)
                                    if comment.like > 0 {
                                        Label("\(comment.like)", systemImage: "hand.thumbsup")
                                            .font(.system(size: 10))
                                            .foregroundStyle(.tertiary)
                                    }
                                }
                            }
                        }
                    }
                    .padding(18)
                }
            }
        }
        .task { await load() }
    }

    private func load() async {
        loading = true
        do {
            let aid = Int(track.aid ?? "") ?? 0
            let result = try await BiliCommentAPI.comments(aid: aid)
            comments = result.items
            total = result.total
            error = nil
        } catch {
            self.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
        loading = false
    }

    private func relativeTime(_ timestamp: Int) -> String {
        guard timestamp > 0 else { return "" }
        let date = Date(timeIntervalSince1970: TimeInterval(timestamp))
        let formatter = RelativeDateTimeFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        return formatter.localizedString(for: date, relativeTo: Date())
    }
}

struct QueueSheet: View {
    @EnvironmentObject private var player: PlayerController
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("播放队列").font(.system(size: 18, weight: .bold))
                    Text("\(player.queue.count) 首").font(.system(size: 11)).foregroundStyle(.secondary)
                }
                Spacer()
                Button("清空") { player.clearQueue() }
                    .disabled(player.queue.isEmpty)
                Button("关闭") { dismiss() }
            }
            .padding(18)

            Divider().opacity(0.4)

            if player.queue.isEmpty {
                EmptyStateView(systemImage: "list.bullet", title: "队列是空的", message: "播放歌曲后，队列会出现在这里。")
                Spacer()
            } else {
                ScrollView {
                    VStack(spacing: 1) {
                        ForEach(Array(player.queue.enumerated()), id: \.element.id) { index, track in
                            HStack(spacing: 6) {
                                TrackRow(
                                    track: track,
                                    index: index + 1,
                                    isCurrent: index == player.currentIndex,
                                    isPlaying: player.isPlaying,
                                    trailing: {
                                        Button {
                                            player.removeFromQueue(id: track.id)
                                        } label: {
                                            Image(systemName: "minus.circle")
                                                .foregroundStyle(.secondary)
                                                .frame(width: 26, height: 26)
                                        }
                                        .buttonStyle(.plain)
                                    },
                                    onPlay: { player.playFromQueue(at: index) }
                                )
                            }
                        }
                    }
                    .padding(12)
                }
            }
        }
    }
}

struct SubtitlePicker: View {
    let options: [OfficialSubtitleOption]
    let onPick: (OfficialSubtitleOption) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("选择官方字幕").font(.system(size: 16, weight: .bold))
                Spacer()
                Button("关闭") { dismiss() }
            }
            ForEach(options) { option in
                Button(option.label) { onPick(option) }
                    .buttonStyle(.bordered)
            }
            Spacer()
        }
        .padding(18)
    }
}

/// 手动搜索歌词候选。
struct LyricSearchSheet: View {
    let track: Track?
    let onPick: (LyricResult?) -> Void
    @Environment(\.dismiss) private var dismiss

    @State private var query = ""
    @State private var candidates: [LyricCandidate] = []
    @State private var loading = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("搜索歌词").font(.system(size: 17, weight: .bold))
                Spacer()
                Button("关闭") { dismiss() }
            }
            HStack(spacing: 8) {
                TextField("曲名 歌手", text: $query)
                    .textFieldStyle(.roundedBorder)
                    .onSubmit { Task { await search() } }
                Button("搜索") { Task { await search() } }
                    .buttonStyle(.borderedProminent)
                    .tint(BiliTheme.primary)
            }
            if loading {
                LoadingState(label: "正在搜索")
            } else {
                ScrollView {
                    VStack(spacing: 6) {
                        ForEach(candidates) { candidate in
                            Button {
                                Task { await pick(candidate) }
                            } label: {
                                HStack(spacing: 10) {
                                    ArtworkView(url: candidate.image, size: 40, cornerRadius: 6, showsShadow: false)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(candidate.trackName).font(.system(size: 13, weight: .medium))
                                        Text("\(candidate.artistName) · \(candidate.albumName)")
                                            .font(.system(size: 11))
                                            .foregroundStyle(.secondary)
                                            .lineLimit(1)
                                    }
                                    Spacer()
                                }
                                .padding(6)
                                .contentShape(.rect)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
        }
        .padding(18)
        .onAppear {
            if let track {
                query = "\(track.title) \(track.artist)"
                Task { await search() }
            }
        }
    }

    private func search() async {
        guard !query.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        loading = true
        candidates = await LyricsService.shared.searchCandidates(query)
        loading = false
    }

    private func pick(_ candidate: LyricCandidate) async {
        guard let track else { return }
        let result = await LyricsService.shared.chooseCandidate(candidate, for: track)
        onPick(result)
    }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }
}
