import SwiftUI

/// 发现页：音乐区排行榜 + 音乐频道推荐。
struct DiscoverView: View {
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var app: AppState

    @State private var featured: [VideoInfo] = []
    @State private var ranking: [VideoInfo] = []
    @State private var loading = true
    @State private var loadingMore = false
    @State private var page = 1
    @State private var hasMore = false
    @State private var error: String?

    private static let pageSize = 12

    var body: some View {
        PageShell {
            MusicHero(
                eyebrow: "B站音乐区排行榜",
                title: "发现新声音",
                subtitle: "精选热门音乐投稿，用更接近音乐应用的方式探索今天值得播放的内容。",
                image: ranking.first?.pic ?? featured.first?.pic,
                tone: .pink,
                action: AnyView(
                    ActionButton(
                        title: "播放全部",
                        systemImage: "play.fill",
                        disabled: loading || (ranking.isEmpty && featured.isEmpty)
                    ) {
                        playAll()
                    }
                )
            )

            if loading {
                LoadingState(label: "正在获取排行榜")
            } else if ranking.isEmpty && featured.isEmpty, let error {
                ErrorState(message: error) { Task { await load(reset: true) } }
            } else {
                if !ranking.isEmpty {
                    MusicSection(title: "热门排行榜", systemImage: "chart.line.uptrend.xyaxis") {
                    VStack(spacing: 1) {
                        ForEach(Array(ranking.prefix(30).enumerated()), id: \.element.id) { index, video in
                            TrackRow(
                                track: video.track,
                                index: index + 1,
                                isCurrent: player.currentTrack?.id == video.track.id,
                                isPlaying: player.isPlaying
                            ) {
                                player.playNow(video.track)
                            } onPreload: {
                                player.prefetch(video.track)
                            }
                        }
                    }
                    }
                }

                if !featured.isEmpty {
                    MusicSection(title: "精选推荐", systemImage: "sparkles") {
                    FeaturedGrid {
                        ForEach(Array(featured.enumerated()), id: \.element.id) { index, video in
                            FeaturedTrackCard(
                                track: video.track,
                                index: index + 1,
                                isCurrent: player.currentTrack?.id == video.track.id
                            ) {
                                player.playNow(video.track)
                            } onPreload: {
                                player.prefetch(video.track)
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
                                    Task { await loadMore() }
                                }
                            }
                            Spacer()
                        }
                        .padding(.top, 6)
                    }
                    }
                }
            }
        }
        .task { if ranking.isEmpty && featured.isEmpty { await load(reset: true) } }
    }

    private func playAll() {
        let tracks = (ranking + featured).prefix(24).map(\.track)
        guard !tracks.isEmpty else { return }
        player.playAll(Array(tracks))
    }

    private func load(reset: Bool) async {
        if reset {
            loading = true
            error = nil
        }
        async let channel = try? BiliDiscoverAPI.musicChannel(page: 1, pageSize: Self.pageSize)
        async let rank = try? BiliDiscoverAPI.musicRanking()
        let (channelItems, rankItems) = await (channel, rank)

        if let channelItems { featured = channelItems }
        if let rankItems { ranking = rankItems }

        if featured.isEmpty && ranking.isEmpty {
            error = "暂时无法获取音乐内容，请检查网络后重试。"
        } else {
            error = nil
            page = 1
            hasMore = featured.count >= Self.pageSize
        }
        loading = false
    }

    private func loadMore() async {
        guard !loadingMore, hasMore else { return }
        loadingMore = true
        defer { loadingMore = false }
        do {
            let next = page + 1
            let incoming = try await BiliDiscoverAPI.musicChannel(page: next, pageSize: Self.pageSize)
            let known = Set(featured.map(\.id))
            let unique = incoming.filter { !known.contains($0.id) }
            featured += unique
            page = next
            hasMore = incoming.count >= Self.pageSize && !unique.isEmpty
        } catch {
            app.showToast("加载更多失败，请稍后再试")
        }
    }
}
