import SwiftUI
#if os(macOS)
import AppKit
#endif

/// 播客页：读取关注 UP 主的视频动态，按日期分组呈现。
struct PodcastsView: View {
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var auth: AuthController
    @EnvironmentObject private var app: AppState

    @State private var videos: [DynamicVideo] = []
    @State private var loading = true
    @State private var loadingMore = false
    @State private var error: String?
    @State private var hasMore = false
    @State private var offset = ""
    @State private var selectedDateKey = PodcastDateFilter.today.dateKey

    private enum PodcastDateFilter: String, CaseIterable, Identifiable {
        case today = "今天"
        case yesterday = "昨天"
        case dayBeforeYesterday = "前天"

        var id: String { rawValue }

        var dateKey: String {
            let calendar = Calendar.current
            let offset: Int
            switch self {
            case .today: offset = 0
            case .yesterday: offset = 1
            case .dayBeforeYesterday: offset = 2
            }
            let date = calendar.date(byAdding: .day, value: -offset, to: calendar.startOfDay(for: Date())) ?? Date()
            return Self.key(for: date)
        }

        static func key(for date: Date) -> String {
            let formatter = DateFormatter()
            formatter.dateFormat = "yyyy-MM-dd"
            formatter.locale = Locale(identifier: "zh_CN")
            return formatter.string(from: date)
        }
    }

    private let columns = [GridItem(.adaptive(minimum: 190, maximum: 250), spacing: 18)]

    var body: some View {
        PageShell {
            MusicHero(
                eyebrow: "Following",
                title: "播客",
                subtitle: auth.isLoggedIn
                    ? "关注 UP 主的最新投稿，像播客一样按日期连续收听。"
                    : "登录 B站后，可在这里追踪关注 UP 主的最新内容。",
                image: videos.first?.coverUrl,
                tone: .purple,
                action: videos.isEmpty ? nil : AnyView(
                    ActionButton(title: "播放动态", systemImage: "play.fill") {
                        player.playAll(visibleVideos.map(\.track))
                    }
                )
            )

            if !auth.isLoggedIn {
                VStack(spacing: 12) {
                    EmptyStateView(
                        systemImage: "person.crop.circle.badge.exclamationmark",
                        title: "需要登录",
                        message: "登录后即可读取关注动态。"
                    )
                    ActionButton(title: "扫码登录", systemImage: "qrcode") {
                        auth.showLogin = true
                    }
                }
            } else if loading {
                LoadingState(label: "正在获取关注动态")
            } else if let error {
                ErrorState(message: error) { Task { await load(reset: true) } }
            } else if videos.isEmpty {
                EmptyStateView(
                    systemImage: "dot.radiowaves.left.and.right",
                    title: "暂无动态",
                    message: "关注一些音乐 UP 主后，他们的新投稿会出现在这里。"
                )
            } else {
                if visibleVideos.isEmpty {
                    EmptyStateView(
                        systemImage: "calendar.badge.exclamationmark",
                        title: "该日期暂无动态",
                        message: hasMore ? "正在继续加载更早的动态。" : "可以切换日期，或稍后刷新。"
                    )
                        .overlay(alignment: .topTrailing) {
                            if loadingMore {
                                ProgressView().controlSize(.small).padding(8)
                            }
                        }
                }

                HStack(spacing: 8) {
                    ForEach(PodcastDateFilter.allCases) { filter in
                        Button {
                            selectedDateKey = filter.dateKey
                            if videosByDateKey[filter.dateKey] == nil {
                                Task { await loadUntil(dateKey: filter.dateKey) }
                            }
                        } label: {
                            VStack(alignment: .leading, spacing: 1) {
                                Text(filter.rawValue)
                                    .font(.system(size: 12, weight: .semibold))
                                Text(filter.dateKey)
                                    .font(.system(size: 9.5).monospacedDigit())
                                    .foregroundStyle(.secondary)
                            }
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .contentShape(.rect)
                        }
                        .buttonStyle(.plain)
                        .glassSurface(
                            cornerRadius: 12,
                            tint: selectedDateKey == filter.dateKey ? BiliTheme.primary.opacity(0.22) : nil,
                            interactive: true
                        )
                        .accessibilityIdentifier("podcasts.filter.\(filter.rawValue)")
                    }
                    Spacer(minLength: 0)
                }

                ForEach(groupedByDay, id: \.key) { group in
                    MusicSection(title: group.key, systemImage: "calendar") {
                        LazyVGrid(columns: columns, spacing: 18) {
                            ForEach(group.videos) { video in
                                FeaturedTrackCard(
                                    track: video.track,
                                    isCurrent: player.currentTrack?.id == video.track.id
                                ) {
                                    player.playNow(video.track)
                                }
                            }
                        }
                    }
                }

                if hasMore {
                    HStack {
                        Spacer()
                        if loadingMore {
                            ProgressView().controlSize(.small)
                        } else {
                            ActionButton(title: "获取更多", tone: .subtle) {
                                Task { await load(reset: false) }
                            }
                        }
                        Spacer()
                    }
                }
            }
        }
        .task {
            if auth.isLoggedIn, videos.isEmpty { await load(reset: true) }
        }
        .onChange(of: auth.isLoggedIn) { _, loggedIn in
            if loggedIn { Task { await load(reset: true) } } else { videos = [] }
        }
    }

    private var visibleVideos: [DynamicVideo] {
        videosByDateKey[selectedDateKey] ?? []
    }

    private var videosByDateKey: [String: [DynamicVideo]] {
        Dictionary(grouping: videos) { video in
            video.dateKey
        }
    }

    private var groupedByDay: [(key: String, videos: [DynamicVideo])] {
        var groups: [(key: String, videos: [DynamicVideo])] = []
        for video in visibleVideos {
            let key = displayKey(for: video)
            if let index = groups.firstIndex(where: { $0.key == key }) {
                groups[index].videos.append(video)
            } else {
                groups.append((key, [video]))
            }
        }
        return groups
    }

    private func displayKey(for video: DynamicVideo) -> String {
        guard video.publishedAt > 0 else { return "最近" }
        let formatter = DateFormatter()
        formatter.dateFormat = "M月d日"
        formatter.locale = Locale(identifier: "zh_CN")
        return formatter.string(from: Date(timeIntervalSince1970: TimeInterval(video.publishedAt)))
    }

    private func load(reset: Bool) async {
        if reset {
            loading = true
            offset = ""
        } else {
            guard hasMore, !loadingMore else { return }
            loadingMore = true
        }
        error = nil
        do {
            let page = try await BiliDynamicAPI.followingVideos(pageSize: 24, offset: offset)
            if reset {
                videos = page.videos
            } else {
                let known = Set(videos.map(\.id))
                videos += page.videos.filter { !known.contains($0.id) }
            }
            hasMore = page.hasMore
            offset = page.offset
        } catch {
            self.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
        loading = false
        loadingMore = false
    }

    /// 选中更早日期时最多再拉取 6 页，避免用户面对空白筛选卡。
    private func loadUntil(dateKey targetKey: String) async {
        guard !loadingMore, hasMore, !offset.isEmpty else { return }
        var loadedPages = 0
        while loadedPages < 6, hasMore, !offset.isEmpty,
              videosByDateKey[targetKey]?.isEmpty != false {
            await load(reset: false)
            loadedPages += 1
        }
    }
}

private extension DynamicVideo {
    var dateKey: String {
        guard publishedAt > 0 else { return "unknown" }
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM-dd"
        formatter.locale = Locale(identifier: "zh_CN")
        return formatter.string(from: Date(timeIntervalSince1970: TimeInterval(publishedAt)))
    }
}

// MARK: - 分类

struct CategoriesView: View {
    @EnvironmentObject private var app: AppState

    private struct Category: Identifiable {
        var id: String { label }
        let label: String
        let keyword: String
        let symbol: String
        let colors: [Color]
    }

    private let categories: [Category] = [
        .init(label: "经典", keyword: "经典老歌", symbol: "opticaldisc.fill", colors: [Color(hex: 0xF0576E), Color(hex: 0xFF9A8B)]),
        .init(label: "流行", keyword: "流行音乐", symbol: "sparkles", colors: [Color(hex: 0x3B82F6), Color(hex: 0x7DD3FC)]),
        .init(label: "Jpop", keyword: "Jpop", symbol: "headphones", colors: [Color(hex: 0x8B5CF6), Color(hex: 0xC4B5FD)]),
        .init(label: "摇滚", keyword: "摇滚", symbol: "guitars.fill", colors: [Color(hex: 0xDC2626), Color(hex: 0xFCA5A5)]),
        .init(label: "说唱", keyword: "说唱", symbol: "mic.fill", colors: [Color(hex: 0xD97706), Color(hex: 0xFCD34D)]),
        .init(label: "英文", keyword: "英文歌", symbol: "radio.fill", colors: [Color(hex: 0x0891B2), Color(hex: 0x67E8F9)]),
        .init(label: "日文", keyword: "日文歌", symbol: "music.note", colors: [Color(hex: 0xDB2777), Color(hex: 0xF9A8D4)]),
        .init(label: "二次元", keyword: "二次元音乐", symbol: "wand.and.stars", colors: [Color(hex: 0x7C3AED), Color(hex: 0xA78BFA)]),
        .init(label: "纯音乐", keyword: "纯音乐", symbol: "pianokeys", colors: [Color(hex: 0x059669), Color(hex: 0x6EE7B7)]),
        .init(label: "电音", keyword: "电音", symbol: "waveform.path", colors: [Color(hex: 0x4F46E5), Color(hex: 0xA5B4FC)]),
        .init(label: "Kpop", keyword: "Kpop", symbol: "headphones", colors: [Color(hex: 0x0D9488), Color(hex: 0x5EEAD4)]),
        .init(label: "古风", keyword: "古风音乐", symbol: "leaf.fill", colors: [Color(hex: 0xEA580C), Color(hex: 0xFDBA74)]),
        .init(label: "民谣", keyword: "民谣", symbol: "guitars", colors: [Color(hex: 0x65A30D), Color(hex: 0xBEF264)]),
        .init(label: "爵士", keyword: "爵士乐", symbol: "waveform", colors: [Color(hex: 0x0284C7), Color(hex: 0x7DD3FC)]),
    ]

    private let columns = [GridItem(.adaptive(minimum: 150, maximum: 200), spacing: 14)]

    var body: some View {
        PageShell {
            VStack(alignment: .leading, spacing: 7) {
                Text("音乐分类")
                    .font(.system(size: 11, weight: .bold))
                    .tracking(1.5)
                    .foregroundStyle(.secondary)
                Text("分类")
                    .font(.system(size: 34, weight: .heavy, design: .rounded))
                Text("选择一个方向，直接进入对应词条的视频搜索。")
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
            }

            MusicSection(title: "常见分类", systemImage: "square.grid.2x2.fill") {
                LazyVGrid(columns: columns, spacing: 14) {
                    ForEach(categories) { category in
                        Button {
                            app.search(category.keyword, type: .video)
                        } label: {
                            VStack(alignment: .leading, spacing: 10) {
                                Image(systemName: category.symbol)
                                    .font(.system(size: 22, weight: .semibold))
                                    .foregroundStyle(.white)
                                Spacer(minLength: 0)
                                Text(category.label)
                                    .font(.system(size: 15, weight: .bold))
                                    .foregroundStyle(.white)
                            }
                            .padding(14)
                            .frame(height: 108, alignment: .leading)
                            .frame(maxWidth: .infinity)
                            .background(
                                LinearGradient(
                                    colors: category.colors,
                                    startPoint: .topLeading,
                                    endPoint: .bottomTrailing
                                ),
                                in: .rect(cornerRadius: 14)
                            )
                            .overlay {
                                RoundedRectangle(cornerRadius: 14)
                                    .strokeBorder(.white.opacity(0.2), lineWidth: 0.6)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }
}

// MARK: - 本地下载

struct DownloadsView: View {
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var player: PlayerController
    @State private var confirmClear = false

    var body: some View {
        PageShell {
            MusicHero(
                eyebrow: "Downloads",
                title: "本地下载",
                subtitle: heroSubtitle,
                image: player.downloads.items.first?.track.coverUrl,
                tone: .blue,
                action: AnyView(
                    HStack(spacing: 10) {
                        ActionButton(title: "打开目录", systemImage: "folder", tone: .subtle) {
                            player.downloads.openDownloadDirectory()
                        }
                        if !player.downloads.items.isEmpty {
                            ActionButton(title: "清空", systemImage: "trash", tone: .subtle) {
                                confirmClear = true
                            }
                        }
                    }
                )
            )

            LazyVGrid(
                columns: [GridItem(.adaptive(minimum: 180), spacing: 14)],
                spacing: 14
            ) {
                metric(
                    symbol: "arrow.down.circle.fill",
                    label: "已下载",
                    value: "\(player.downloads.items.count) 首",
                    tint: .blue
                )
                metric(
                    symbol: "internaldrive.fill",
                    label: "占用空间",
                    value: ByteCountFormatter.string(
                        fromByteCount: player.downloads.totalBytes,
                        countStyle: .file
                    ),
                    tint: .green
                )
                metric(
                    symbol: "wifi.slash",
                    label: "离线可听",
                    value: player.downloads.items.isEmpty ? "未开始" : "已就绪",
                    tint: .orange
                )
            }

            MusicSection(title: "下载列表", systemImage: "music.note") {
                if player.downloads.items.isEmpty && player.downloads.pendingTracks.isEmpty {
                    VStack(spacing: 14) {
                        EmptyStateView(
                            systemImage: "arrow.down.circle",
                            title: "还没有本地音乐",
                            message: "在播放栏点击下载按钮，已完成的音乐会出现在这里并可断网播放。"
                        )
                        HStack(spacing: 10) {
                            ActionButton(title: "去发现音乐", systemImage: "sparkles") {
                                app.selection = .discover
                            }
                            ActionButton(title: "下载设置", systemImage: "gearshape", tone: .subtle) {
                                app.selection = .settings
                            }
                        }
                    }
                    .frame(maxWidth: .infinity)
                } else {
                    VStack(spacing: 2) {
                        ForEach(pendingRows) { track in
                            pendingRow(track)
                        }
                        ForEach(Array(player.downloads.items.enumerated()), id: \.element.id) {
                            index, item in
                            offlineRow(item, index: index + 1)
                        }
                    }
                }
            }
        }
        .alert("清空所有下载？", isPresented: $confirmClear) {
            Button("取消", role: .cancel) {}
            Button("清空", role: .destructive) {
                player.downloads.removeAll()
                app.showToast("已清空本地下载")
            }
        } message: {
            Text("这会删除 \(player.downloads.items.count) 首本地音频，无法撤销。")
        }
    }

    private var heroSubtitle: String {
        if player.downloads.items.isEmpty {
            return "下载后即可断网播放；音频保存在你选择的下载目录中。"
        }
        let quality = LibraryStore.settings().downloadQuality.rawValue
        return "\(player.downloads.items.count) 首 · \(formattedSize) · \(quality)"
    }

    private var formattedSize: String {
        ByteCountFormatter.string(
            fromByteCount: player.downloads.totalBytes,
            countStyle: .file
        )
    }

    private var pendingRows: [Track] {
        player.downloads.pendingTracks.values.sorted {
            $0.title.localizedStandardCompare($1.title) == .orderedAscending
        }
    }

    private func pendingRow(_ track: Track) -> some View {
        HStack(spacing: 12) {
            ArtworkView(url: track.coverUrl, size: 42, cornerRadius: 7, showsShadow: false)
            VStack(alignment: .leading, spacing: 3) {
                Text(track.title)
                    .font(.system(size: 14, weight: .medium))
                    .lineLimit(1)
                Text(track.artist)
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                stateView(for: track)
            }
            Spacer(minLength: 12)
            switch player.downloads.state(for: track) {
            case .failed:
                Button("重试") { player.downloads.retry(track) }
                    .buttonStyle(.bordered)
                Button("移除", role: .destructive) { player.downloads.cancel(track) }
                    .buttonStyle(.bordered)
            default:
                Button {
                    player.downloads.cancel(track)
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
                .help("取消下载")
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
    }

    @ViewBuilder
    private func stateView(for track: Track) -> some View {
        switch player.downloads.state(for: track) {
        case .queued:
            Text("等待下载…")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
        case .downloading(let progress):
            HStack(spacing: 8) {
                ProgressView(value: progress)
                    .frame(maxWidth: 220)
                Text(progress.formatted(.percent.precision(.fractionLength(0))))
                    .font(.system(size: 10.5).monospacedDigit())
                    .foregroundStyle(.secondary)
            }
        case .failed(let message):
            Label(message, systemImage: "exclamationmark.triangle.fill")
                .font(.system(size: 11))
                .foregroundStyle(.orange)
                .lineLimit(1)
        case nil:
            Text("准备中…")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
        }
    }

    private func offlineRow(_ item: OfflineTrack, index: Int) -> some View {
        TrackRow(
            track: item.track,
            index: index,
            isCurrent: player.currentTrack?.id == item.track.id,
            isPlaying: player.isPlaying,
            trailing: {
                HStack(spacing: 8) {
                    Label(
                        ByteCountFormatter.string(fromByteCount: item.fileSize, countStyle: .file),
                        systemImage: "internaldrive"
                    )
                    .font(.system(size: 10.5))
                    .foregroundStyle(.secondary)
                    .labelStyle(.titleAndIcon)

                    Button {
                        player.downloads.remove(item.track)
                        app.showToast("已删除本地文件")
                    } label: {
                        Image(systemName: "trash")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(.secondary)
                            .frame(width: 28, height: 28)
                    }
                    .buttonStyle(.plain)
                    .help("删除本地下载")
                }
            },
            onPlay: { player.playNow(item.track) }
        )
        .contextMenu {
            Button("播放", systemImage: "play.fill") {
                player.playNow(item.track)
            }
            Button("下一首播放", systemImage: "text.line.first.and.arrowtriangle.forward") {
                player.playNext(item.track)
            }
            Divider()
            Button("在 Finder 中显示", systemImage: "folder") {
                #if os(macOS)
                if let url = player.downloads.localURL(for: item.track) {
                    NSWorkspace.shared.activateFileViewerSelecting([url])
                }
                #endif
            }
            Button("删除下载", systemImage: "trash", role: .destructive) {
                player.downloads.remove(item.track)
            }
        }
    }

    private func metric(symbol: String, label: String, value: String, tint: Color) -> some View {
        HStack(spacing: 12) {
            Image(systemName: symbol)
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(tint)
                .frame(width: 38, height: 38)
                .background(tint.opacity(0.12), in: .rect(cornerRadius: 10))
            VStack(alignment: .leading, spacing: 1) {
                Text(label)
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                Text(value)
                    .font(.system(size: 15, weight: .semibold))
            }
            Spacer(minLength: 0)
        }
        .padding(14)
        .frame(maxWidth: .infinity)
        .glassSurface(cornerRadius: 14)
    }
}
