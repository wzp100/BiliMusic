import SwiftUI

struct PanelHeading: View {
    @Environment(Navigation.self) var nav
    let title: String
    var body: some View {
        HStack {
            IconAction("panel.close", "chevron.down", "收起") { nav.panel = nil }
            Text(title).font(.title2.bold())
            Spacer()
        }.padding(.horizontal, 12).padding(.top, 4)
    }
}

struct PlayButton: View {
    @Environment(MusicClient.self) var client
    var large = false
    var body: some View {
        let running = client.player?.wantsPlay == true
        Button { client.send(running ? .pause : .resume) } label: {
            Image(systemName: running ? "pause.fill" : "play.fill")
                .font(large ? .title : .headline)
                .frame(width: large ? 62 : 42, height: large ? 62 : 42)
                .foregroundStyle(.white)
                .background(Palette.colorAction, in: Circle())
        }
        .buttonStyle(.plain).accessibilityIdentifier(running ? "playback.pause" : "playback.resume")
        .accessibilityLabel(running ? "暂停" : "播放")
    }
}

private struct ArtistLink: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    let name: String
    let id: String

    var body: some View {
        Button {
            nav.select(.search)
            nav.query = name
            client.send(.browse(feed: .users, query: name))
        } label: {
            Text(name).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
        }.buttonStyle(.plain)
            .accessibilityHint("查找 UP 主")
            .accessibilityIdentifier(id)
    }
}

struct MiniPlayer: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    let wide: Bool
    var body: some View {
        let track = client.player?.current?.track
        VStack(spacing: 0) {
            MiniTimeline()
            HStack(spacing: wide ? 12 : 4) {
                Button { nav.panel = .player } label: {
                    Cover(url: track?.coverUrl ?? "", edge: 46).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel("展开播放器")
                    .accessibilityIdentifier("playback.expanded")
                VStack(alignment: .leading, spacing: 3) {
                    Button { nav.panel = .player } label: {
                        Text(track?.title ?? "未在播放").font(.headline).lineLimit(1)
                            .frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityIdentifier("player.title")
                    if let track, !track.artist.isEmpty {
                        ArtistLink(name: track.artist, id: "playback.mini.artist")
                            .font(.subheadline).foregroundStyle(.secondary)
                    } else if track == nil {
                        Text("选择一首歌曲").font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                if wide {
                    if let track { Favorite(track: track) }
                    IconAction("playback.previous", "backward.fill", "上一首") { client.send(.previous) }
                }
                PlayButton()
                IconAction("playback.next", "forward.fill", "下一首") { client.send(.next) }
                IconAction("queue.open", "list.bullet", "播放队列") { nav.panel = .queue }
                if wide { Volume().frame(maxWidth: 220) }
            }.padding(.horizontal, 12).padding(.vertical, 8)
        }
        .background(.bar)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("playback.restore")
    }
}

private struct MiniTimeline: View {
    @Environment(MusicClient.self) var client
    var body: some View {
        let total = max(1, client.duration)
        ProgressView(value: Double(min(client.position, total)), total: Double(total))
            .progressViewStyle(.linear)
            .animation(.linear(duration: 0.24), value: client.position)
    }
}

struct ExpandedPlayer: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    private var reading: Bool { nav.reading }
    var body: some View {
        let track = client.player?.current?.track
        VStack(spacing: 0) {
            HStack(spacing: 4) {
                IconAction("panel.close", "chevron.down", "收起") { nav.panel = nil }
                Spacer()
                IconAction("lyrics.display", "quote.bubble", "歌词", active: reading) {
                    nav.reading.toggle()
                    if nav.reading && client.lyrics?.status == .empty { client.send(.retryLyrics) }
                }
                IconAction("lyrics.tools", "slider.horizontal.3", "歌词匹配") { nav.panel = .lyrics }
                IconAction("queue.open", "list.bullet", "播放队列") { nav.panel = .queue }
                if let track {
                    IconAction("playback.comments", "text.bubble", "评论") { nav.comments(track, client) }
                }
                #if os(macOS)
                DesktopControls()
                #endif
            }.padding(.horizontal, 12).padding(.top, 4)
            GeometryReader { geo in
                let split = geo.size.width >= Palette.layoutCompact ||
                    (geo.size.width > geo.size.height && geo.size.width >= 560)
                let edge = min(Palette.layoutArtwork, geo.size.width * (split ? 0.35 : 0.76), max(112, geo.size.height - 304))
                HStack(alignment: .center, spacing: 16) {
                    ScrollView(showsIndicators: false) {
                        VStack(spacing: 16) {
                            if reading && !split {
                                LyricLines().frame(height: edge)
                            } else {
                                Cover(url: track?.coverUrl ?? "", edge: edge)
                                    .shadow(color: .black.opacity(0.16), radius: 12, y: 10)
                                    .padding(.bottom, 10)
                            }
                            HStack(spacing: 4) {
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(track?.title ?? "未在播放").font(.title3.bold()).lineLimit(2)
                                        .accessibilityIdentifier("player.title")
                                    if let track, !track.artist.isEmpty {
                                        ArtistLink(name: track.artist, id: "playback.artist").foregroundStyle(.tint)
                                        if let album = track.albumTitle, !album.isEmpty {
                                            Text(album).font(.caption).lineLimit(1).foregroundStyle(.secondary)
                                        }
                                    }
                                }.frame(maxWidth: .infinity, alignment: .leading)
                                if let track {
                                    Favorite(track: track)
                                    IconAction("playlist.pick", "plus.circle", "加入歌单") { nav.sheet = .add(track) }
                                }
                            }
                            Timeline().id(client.player?.instance)
                            Transport()
                            Volume()
                            PlaybackStatus()
                        }
                        .frame(maxWidth: 480, minHeight: max(100, geo.size.height - 32))
                        .padding(.vertical, 16).padding(.horizontal, 8)
                        .frame(maxWidth: .infinity)
                    }.frame(maxWidth: .infinity)
                    if split && (client.settings?.showLyrics != false || reading) {
                        LyricLines().frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                }.padding(.horizontal, Palette.spacingMedium)
            }
        }
        .background(LinearGradient(colors: [Palette.colorPrimary.opacity(0.16), Palette.colorSecondary.opacity(0.06), .clear],
                                   startPoint: .top, endPoint: .bottom).ignoresSafeArea())
    }
}

private struct PlaybackStatus: View {
    @Environment(MusicClient.self) var client
    var body: some View {
        switch client.player?.phase {
        case .playing: Text("正在播放").font(.caption).accessibilityIdentifier("player.playing")
        case .loading, .buffering: Text("正在缓冲…").font(.caption).accessibilityIdentifier("player.buffering")
        case .failed: Text("无法播放，请重试").accessibilityIdentifier("player.failed")
        default: EmptyView()
        }
    }
}

private struct Transport: View {
    @Environment(MusicClient.self) var client
    var body: some View {
        if let value = client.player {
            HStack(spacing: 3) {
                IconAction("playback.shuffle", "shuffle", "随机播放", active: value.shuffled) { client.send(.toggleShuffle) }
                Spacer(minLength: 0)
                IconAction("playback.previous", "backward.fill", "上一首") { client.send(.previous) }
                Spacer(minLength: 0)
                PlayButton(large: true)
                Spacer(minLength: 0)
                IconAction("playback.next", "forward.fill", "下一首") { client.send(.next) }
                Spacer(minLength: 0)
                IconAction("playback.repeat", value.repeatMode == .one ? "repeat.1" : "repeat",
                           value.repeatMode == .none ? "顺序播放" : value.repeatMode == .one ? "单曲循环" : "列表循环",
                           active: value.repeatMode != .none) { client.send(.cycleRepeat) }
            }
        }
    }
}

private struct Volume: View {
    @Environment(MusicClient.self) var client
    @State private var preview: Double?
    var body: some View {
        if let state = client.player {
            let value = preview ?? state.volume
            HStack(spacing: 6) {
                IconAction("playback.mute", state.muted ? "speaker.slash" : "speaker.wave.1",
                           state.muted ? "取消静音" : "静音", active: state.muted) { client.send(.toggleMute) }
                Slider(value: Binding(get: { value }, set: { preview = $0 }), in: 0...1,
                       onEditingChanged: { active in
                    if !active, let current = preview { client.send(.setVolume(volume: current)); preview = nil }
                })
                .accessibilityLabel("音量").accessibilityIdentifier("playback.volume")
                Text("\(Int((value * 100).rounded()))%").monospacedDigit().font(.caption)
                    .accessibilityIdentifier("volume.value")
            }
        }
    }
}

private struct Timeline: View {
    @Environment(MusicClient.self) var client
    @State private var drag: Double?
    private func time(_ value: Int64) -> String {
        let seconds = max(0, value / 1000)
        return String(format: "%lld:%02lld", seconds / 60, seconds % 60)
    }
    var body: some View {
        let total = max(1, client.duration)
        let now = min(drag ?? Double(client.position), Double(total))
        VStack(spacing: 2) {
            Slider(value: Binding(get: { now }, set: { drag = $0 }), in: 0...Double(total),
                   onEditingChanged: { active in
                if !active, let current = drag { client.send(.seek(positionMs: Int64(current))); drag = nil }
            })
            .accessibilityIdentifier("playback.seek").accessibilityLabel("播放进度")
            HStack {
                Text(time(Int64(now))).accessibilityIdentifier("player.position")
                Spacer()
                Text("-" + time(total - Int64(now)))
            }.font(.caption.monospacedDigit()).foregroundStyle(.secondary)
        }
    }
}

struct QueuePanel: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    @State private var editing = false
    @State private var chosen: Set<Int64> = []
    var body: some View {
        PanelHeading(title: "播放队列 · \(client.queue.count)")
        Chips {
            Pill("queue.edit", editing ? "完成" : "批量选择") { editing.toggle(); chosen.removeAll() }
            if !chosen.isEmpty {
                Pill("queue.remove.selected", "移除所选") {
                    client.send(.removeItems(keys: Array(chosen)))
                    chosen.removeAll()
                }
            }
            Pill("playback.queue.clear", "清空队列") {
                nav.confirm("清空队列并停止播放？") { client.send(.clearQueue) }
            }
        }.padding(.horizontal)
        ScrollView {
            LazyVStack(spacing: 10) {
                ForEach(Array(client.queue.enumerated()), id: \.element.key) { index, item in
                    HStack(spacing: 4) {
                        Button {
                            if editing {
                                if !chosen.insert(item.key).inserted { chosen.remove(item.key) }
                            } else { client.send(.selectItem(key: item.key)) }
                        } label: {
                            HStack(spacing: 4) {
                                if editing {
                                    Image(systemName: chosen.contains(item.key) ? "checkmark.circle.fill" : "circle")
                                        .accessibilityHidden(true)
                                }
                                Caption(title: item.track.title, detail: item.track.artist)
                                    .foregroundStyle(client.player?.current?.key == item.key ? Color.accentColor : Color.primary)
                            }.frame(minHeight: 44).contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityIdentifier("playback.queue.select")
                            .accessibilityAddTraits(editing && chosen.contains(item.key) ? .isSelected : [])
                        if index > 0 {
                            IconAction("playback.queue.move", "arrow.up", "上移") {
                                client.send(.moveItem(key: item.key, to: Int32(index - 1)))
                            }
                        }
                        IconAction("playlist.pick", "plus.circle", "加入歌单") { nav.sheet = .add(item.track) }
                        IconAction("playback.queue.remove", "xmark", "移除") { client.send(.removeItems(keys: [item.key])) }
                    }
                }
            }.padding()
        }.accessibilityIdentifier("queue.list")
    }
}
