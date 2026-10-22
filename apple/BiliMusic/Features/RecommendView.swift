import SwiftUI

/// 推荐页：音乐中心热歌榜 + 新歌速递。
struct RecommendView: View {
    @EnvironmentObject private var player: PlayerController

    @State private var ranking: [MusicSong] = []
    @State private var newSongs: [MusicSong] = []
    @State private var loading = true
    @State private var error: String?

    var body: some View {
        PageShell {
            MusicHero(
                eyebrow: "For You",
                title: "推荐",
                subtitle: "来自 B站音乐中心的热歌与新歌，用更接近音乐应用的方式呈现。",
                image: ranking.first?.coverUrl ?? newSongs.first?.coverUrl,
                tone: .red,
                action: AnyView(
                    ActionButton(
                        title: "播放推荐",
                        systemImage: "play.fill",
                        disabled: loading || (ranking.isEmpty && newSongs.isEmpty)
                    ) {
                        let songs = ranking.isEmpty ? newSongs : ranking
                        player.playAll(songs.prefix(30).map(\.track))
                    }
                )
            )

            if loading {
                LoadingState(label: "正在获取音乐中心")
            } else if let error {
                ErrorState(message: error) { Task { await load() } }
            } else {
                if !newSongs.isEmpty {
                    MusicSection(title: "新歌速递", systemImage: "sparkles") {
                        FeaturedGrid {
                            ForEach(Array(newSongs.prefix(6).enumerated()), id: \.element.id) { index, song in
                                FeaturedTrackCard(
                                    track: song.track,
                                    index: index + 1,
                                    isCurrent: player.currentTrack?.id == song.bvid
                                ) {
                                    player.playNow(song.track)
                                }
                            }
                        }
                    }
                }

                MusicSection(title: "热歌榜", systemImage: "flame.fill") {
                    VStack(spacing: 1) {
                        ForEach(Array(ranking.prefix(30).enumerated()), id: \.element.id) { index, song in
                            TrackRow(
                                track: song.track,
                                index: index + 1,
                                isCurrent: player.currentTrack?.id == song.bvid,
                                isPlaying: player.isPlaying
                            ) {
                                player.playNow(song.track)
                            }
                        }
                    }
                }
            }
        }
        .task { if ranking.isEmpty && newSongs.isEmpty { await load() } }
    }

    private func load() async {
        loading = true
        error = nil
        var success = false
        if let rank = try? await BiliMusicAPI.comprehensiveRank(pageSize: 30) {
            ranking = rank
            success = success || !rank.isEmpty
        }
        if let fresh = try? await BiliMusicAPI.newSongs() {
            newSongs = fresh
            success = success || !fresh.isEmpty
        }
        if !success { error = "音乐中心暂时不可用，请稍后重试。" }
        loading = false
    }
}
