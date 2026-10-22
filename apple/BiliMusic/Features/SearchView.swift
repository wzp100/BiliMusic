import SwiftUI

/// 搜索页：视频 / UP 主双类型，支持分页与「进入 UP 主空间」。
struct SearchView: View {
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var player: PlayerController

    @State private var query = ""
    @State private var submitted = ""
    @State private var type: AppState.SearchType = .video
    @State private var videos: [SearchItem] = []
    @State private var users: [UpUser] = []
    @State private var page = 1
    @State private var totalPages = 1
    @State private var loading = false
    @State private var error: String?
    @State private var selectedUser: UpUser?

    var body: some View {
        PageShell {
            VStack(alignment: .leading, spacing: 16) {
                VStack(alignment: .leading, spacing: 7) {
                    Text("搜索")
                        .font(.system(size: 34, weight: .heavy, design: .rounded))
                    Text("在 Bilibili 里寻找音乐、UP 主与灵感。")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }

                SearchToolbar(
                    query: $query,
                    type: $type,
                    onSubmit: submit,
                    onTypeChange: {
                        if !submitted.isEmpty { submit() }
                    }
                )
            }

            if loading {
                LoadingState(label: "正在搜索")
            } else if let error {
                ErrorState(message: error)
            } else if submitted.isEmpty {
                EmptyStateView(
                    systemImage: "magnifyingglass",
                    title: "从一个关键词开始",
                    message: "试试「周杰伦」「City Pop」或某个 UP 主的名字。"
                )
            } else if type == .video {
                videoResults
            } else {
                userResults
            }
        }
        .onAppear {
            if query.isEmpty, !app.searchQuery.isEmpty {
                query = app.searchQuery
                type = app.searchType
                submit()
            } else if app.selectedArtist != nil {
                type = .user
            }
        }
    }

    // MARK: - 结果

    private var videoResults: some View {
        MusicSection(title: "视频结果", systemImage: "play.rectangle.fill") {
            if videos.isEmpty {
                EmptyStateView(
                    systemImage: "music.note.list",
                    title: "没有找到结果",
                    message: "换一个关键词，或尝试搜索 UP 主。"
                )
            } else {
                VStack(spacing: 1) {
                    ForEach(Array(videos.enumerated()), id: \.element.id) { index, item in
                        TrackRow(
                            track: item.track,
                            index: (page - 1) * 20 + index + 1,
                            isCurrent: player.currentTrack?.id == item.bvid,
                            isPlaying: player.isPlaying,
                            trailing: {
                                HStack(spacing: 8) {
                                    Text(formatPlayCount(item.play))
                                        .font(.system(size: 11))
                                        .foregroundStyle(.tertiary)
                                    LikeButton(track: item.track)
                                }
                            },
                            onPlay: { player.playNow(item.track) }
                        )
                    }
                }
                pagination
            }
        }
    }

    private var userResults: some View {
        MusicSection(title: "UP 主", systemImage: "person.2.fill") {
            if users.isEmpty {
                EmptyStateView(
                    systemImage: "person.crop.circle.badge.questionmark",
                    title: "没有找到 UP 主",
                    message: "试试完整昵称，或切换到视频搜索。"
                )
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 240), spacing: 14)], spacing: 14) {
                    ForEach(users) { user in
                        Button {
                            selectedUser = user
                        } label: {
                            HStack(spacing: 12) {
                                ArtworkView(url: user.avatar, size: 52, cornerRadius: 26, showsShadow: false)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(user.name)
                                        .font(.system(size: 14, weight: .semibold))
                                        .lineLimit(1)
                                    Text("\(formatPlayCount(user.fans)) 粉丝 · \(user.videos) 投稿")
                                        .font(.system(size: 11.5))
                                        .foregroundStyle(.secondary)
                                    if !user.sign.isEmpty {
                                        Text(user.sign)
                                            .font(.system(size: 11))
                                            .foregroundStyle(.tertiary)
                                            .lineLimit(1)
                                    }
                                }
                                Spacer(minLength: 0)
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 11, weight: .semibold))
                                    .foregroundStyle(.tertiary)
                            }
                            .padding(12)
                            .contentShape(.rect)
                        }
                        .buttonStyle(.plain)
                        .glassSurface(cornerRadius: 14)
                    }
                }
                pagination
            }
        }
        .sheet(item: $selectedUser) { user in
            ArtistSpaceView(user: user)
                .environmentObject(player)
                .environmentObject(app)
                #if os(macOS)
                .frame(minWidth: 640, minHeight: 560)
                #endif
        }
    }

    private var pagination: some View {
        HStack(spacing: 12) {
            Spacer()
            Button {
                page = max(1, page - 1)
                Task { await performSearch() }
            } label: {
                Image(systemName: "chevron.left")
            }
            .disabled(page <= 1)
            Text("第 \(page) / \(max(totalPages, 1)) 页")
                .font(.system(size: 12).monospacedDigit())
                .foregroundStyle(.secondary)
            Button {
                page = min(totalPages, page + 1)
                Task { await performSearch() }
            } label: {
                Image(systemName: "chevron.right")
            }
            .disabled(page >= totalPages)
            Spacer()
        }
        .buttonStyle(.borderless)
        .padding(.top, 8)
    }

    // MARK: - 请求

    private func submit() {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        submitted = trimmed
        page = 1
        Task { await performSearch() }
    }

    private func performSearch() async {
        loading = true
        error = nil
        do {
            if type == .video {
                let result = try await BiliSearchAPI.searchVideo(keyword: submitted, page: page)
                videos = result.items
                totalPages = result.totalPages
                users = []
            } else {
                let result = try await BiliSearchAPI.searchUser(keyword: submitted, page: page)
                users = result.items
                totalPages = result.totalPages
                videos = []
            }
        } catch {
            self.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
        loading = false
    }
}

/// 搜索输入区：iOS 首行放搜索框，类型切换收进键盘工具栏，
/// macOS 仍然保持一行三段布局。
struct SearchToolbar: View {
    @Binding var query: String
    @Binding var type: AppState.SearchType
    let onSubmit: () -> Void
    let onTypeChange: () -> Void

    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @FocusState private var queryFocused: Bool

    private var isCompact: Bool { horizontalSizeClass == .compact }

    var body: some View {
        if isCompact {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .foregroundStyle(.secondary)
                    TextField("搜索音乐、UP 主", text: $query)
                        .textFieldStyle(.plain)
                        .focused($queryFocused)
                        .submitLabel(.search)
                        .onSubmit(onSubmit)
                    if !query.isEmpty {
                        Button {
                            query = ""
                            queryFocused = true
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(.tertiary)
                        }
                        .buttonStyle(.plain)
                    }

                    if queryFocused {
                        Button {
                            queryFocused = false
                            if query.trimmingCharacters(in: .whitespaces).isEmpty {
                                type = .video
                            } else {
                                onSubmit()
                            }
                        } label: {
                            Text("完成")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundStyle(BiliTheme.primary)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 13)
                .glassSurface(cornerRadius: 14)
                .toolbar {
                    ToolbarItemGroup(placement: .keyboard) {
                        Picker("搜索类型", selection: $type) {
                            ForEach(AppState.SearchType.allCases) { item in
                                Text(item.label).tag(item)
                            }
                        }
                        .pickerStyle(.segmented)
                        .onChange(of: type) { _, _ in onTypeChange() }

                        Spacer()

                        Button {
                            queryFocused = false
                            onSubmit()
                        } label: {
                            Text("搜索")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundStyle(BiliTheme.primary)
                        }
                        .disabled(query.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }

                if !queryFocused {
                    HStack(spacing: 8) {
                        Image(systemName: "slider.horizontal.3")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(.secondary)
                        Menu {
                            Picker("搜索类型", selection: $type) {
                                ForEach(AppState.SearchType.allCases) { item in
                                    Text(item.label).tag(item)
                                }
                            }
                            .pickerStyle(.inline)
                            .labelsHidden()
                            .onChange(of: type) { _, _ in onTypeChange() }
                        } label: {
                            Text("搜索 \(type.label)")
                                .font(.system(size: 13, weight: .semibold))
                        }
                    }
                }
            }
        } else {
            HStack(spacing: 10) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .foregroundStyle(.secondary)
                    TextField("搜索音乐、UP 主", text: $query)
                        .textFieldStyle(.plain)
                        .focused($queryFocused)
                        .onSubmit(onSubmit)
                    if !query.isEmpty {
                        Button {
                            query = ""
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(.tertiary)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 11)
                .glassSurface(cornerRadius: 12)

                Picker("", selection: $type) {
                    ForEach(AppState.SearchType.allCases) { item in
                        Text(item.label).tag(item)
                    }
                }
                .pickerStyle(.segmented)
                .frame(width: 150)
                .onChange(of: type) { _, _ in onTypeChange() }

                ActionButton(title: "搜索", systemImage: "arrow.right") {
                    onSubmit()
                }
                .disabled(query.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
    }
}

/// UP 主空间：像音乐人主页一样浏览投稿。
struct ArtistSpaceView: View {
    let user: UpUser
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var player: PlayerController

    @State private var videos: [SearchItem] = []
    @State private var loading = true
    @State private var error: String?
    @State private var page = 1
    @State private var total = 0

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 16) {
                ArtworkView(url: user.avatar, size: 84, cornerRadius: 42)
                VStack(alignment: .leading, spacing: 5) {
                    Text(user.name)
                        .font(.system(size: 24, weight: .bold))
                    Text("\(formatPlayCount(user.fans)) 粉丝 · \(formatPlayCount(user.videos)) 投稿")
                        .font(.system(size: 12.5))
                        .foregroundStyle(.secondary)
                    if !user.sign.isEmpty {
                        Text(user.sign)
                            .font(.system(size: 12))
                            .foregroundStyle(.tertiary)
                            .lineLimit(2)
                    }
                }
                Spacer()
                ActionButton(title: "播放全部", systemImage: "play.fill", disabled: videos.isEmpty) {
                    player.playAll(videos.map(\.track))
                }
                Button {
                    dismiss()
                } label: {
                    Image(systemName: "xmark")
                }
                .buttonStyle(.borderless)
            }
            .padding(22)

            Divider().opacity(0.4)

            if loading {
                LoadingState(label: "正在读取投稿")
                Spacer()
            } else if let error {
                ErrorState(message: error) { Task { await load() } }
                Spacer()
            } else {
                ScrollView {
                    VStack(spacing: 1) {
                        ForEach(Array(videos.enumerated()), id: \.element.id) { index, video in
                            TrackRow(
                                track: video.track,
                                index: (page - 1) * 30 + index + 1,
                                isCurrent: player.currentTrack?.id == video.bvid,
                                isPlaying: player.isPlaying
                            ) {
                                player.playNow(video.track)
                            }
                        }
                        if videos.count < total {
                            ActionButton(title: "加载更多", tone: .subtle) {
                                Task { await load(more: true) }
                            }
                            .padding(.vertical, 18)
                        }
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 12)
                }
            }
        }
        .background(.background)
        .task { if videos.isEmpty { await load() } }
    }

    private func load(more: Bool = false) async {
        loading = !more
        if !more { page = 1 }
        do {
            let result = try await BiliSearchAPI.userVideos(mid: user.mid, page: page, pageSize: 30)
            videos = more ? videos + result.items : result.items
            total = result.total
            error = nil
        } catch {
            self.error = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
        loading = false
    }
}
