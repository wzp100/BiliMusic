import SwiftUI

struct LyricLines: View {
    @Environment(MusicClient.self) var client
    @State private var manual = false
    @ScaledMetric(relativeTo: .body) private var normal = Palette.lyricsNormalFontSize
    @ScaledMetric(relativeTo: .title3) private var active = Palette.lyricsActiveFontSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let lines = client.lyrics?.lines ?? []
        GeometryReader { geo in
            ScrollViewReader { scroll in
                ScrollView(showsIndicators: false) {
                    LazyVStack(alignment: .leading, spacing: Palette.lyricsLineSpacing) {
                        ForEach(lines.indices, id: \.self) { index in
                            let current = Int32(index) == client.line
                            Button {
                                manual = false
                                client.send(.seekLine(index: Int32(index)))
                            } label: {
                                Text(lines[index].text)
                                    .multilineTextAlignment(.leading)
                                    .font(.system(size: current ? active : normal, weight: current ? .bold : .regular))
                                    .foregroundStyle(current ? Color.accentColor : Color.primary.opacity(0.68))
                                    .fixedSize(horizontal: false, vertical: true)
                                    .frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .disabled(client.lyrics?.synced != true)
                            .accessibilityIdentifier("lyrics.seek")
                            .accessibilityValue(current ? "on" : "off")
                            .id(Int32(index))
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, geo.size.height * 0.4)
                }
                .simultaneousGesture(DragGesture(minimumDistance: 8).onChanged { _ in manual = true })
                .mask(LinearGradient(colors: [.clear, .black, .black, .black, .black, .clear],
                                     startPoint: .top, endPoint: .bottom))
                .onChange(of: client.lyrics?.trackId) { _, _ in manual = false }
                .onChange(of: client.line, initial: true) { _, index in
                    if !manual, let index {
                        withAnimation(reduceMotion ? nil : .easeOut(duration: 0.25)) {
                            scroll.scrollTo(index, anchor: .center)
                        }
                    }
                }
                .overlay(alignment: .bottom) {
                    if manual, let index = client.line {
                        Button("回到当前行") {
                            manual = false
                            withAnimation { scroll.scrollTo(index, anchor: .center) }
                        }.buttonStyle(.bordered)
                    }
                }
                .overlay {
                    if lines.isEmpty { Text(status).foregroundStyle(.secondary).multilineTextAlignment(.center) }
                }
            }
        }.accessibilityElement(children: .contain).accessibilityIdentifier("lyrics.lines")
    }

    private var status: String {
        switch client.lyrics?.status {
        case .loading: "正在匹配歌词…"
        case .instrumental: "纯音乐"
        case .failed: "匹配失败，请重试"
        default: "暂无歌词，可调整匹配或粘贴歌词"
        }
    }
}

struct LyricTools: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    @State private var query = ""
    @State private var text = ""
    var body: some View {
        PanelHeading(title: "歌词匹配")
        ScrollView {
            VStack(alignment: .leading, spacing: Palette.spacingMedium) {
                Text("时间偏移").font(.headline)
                HStack {
                    IconAction("lyrics.slower", "minus", "延后半秒") { client.send(.setOffset(offsetMs: client.offset - 500)) }
                    Text("\(client.offset) ms").monospacedDigit().accessibilityIdentifier("lyrics.offset.value")
                    IconAction("lyrics.offset", "plus", "提前半秒") { client.send(.setOffset(offsetMs: client.offset + 500)) }
                    Pill("lyrics.reset", "重置") { client.send(.setOffset(offsetMs: 0)) }
                }
                FormField(id: "lyrics.query", title: "歌名或歌手", text: $query)
                    .onSubmit { client.send(.searchLyrics(query: query)) }
                Chips {
                    Pill("lyrics.search", "搜索") { client.send(.searchLyrics(query: query)) }
                    Pill("lyrics.subtitle", "字幕语言") { client.send(.subtitles) }
                    Pill("lyrics.retry", "重新匹配") {
                        client.send(.retryLyrics)
                        nav.reading = true
                        nav.panel = .player
                    }
                }
                ForEach(client.candidates, id: \.id) { candidate in
                    Button {
                        client.send(.selectLyrics(id: candidate.id))
                        nav.reading = true
                        nav.panel = .player
                    } label: {
                        Caption(title: candidate.title, detail: [candidate.artist, candidate.album, candidate.language]
                            .filter { !$0.isEmpty }.joined(separator: " · "))
                    }.buttonStyle(.plain).accessibilityIdentifier("lyrics.select")
                }
                Text("粘贴 LRC 或纯文本").font(.headline)
                TextEditor(text: $text).font(.body).frame(minHeight: 124)
                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(.secondary.opacity(0.3)))
                    .autocorrectionDisabled().accessibilityIdentifier("lyrics.text")
                Button("使用这份歌词") {
                    client.send(.importLyrics(text: text))
                    nav.reading = true
                    nav.panel = .player
                }
                .buttonStyle(.borderedProminent).accessibilityIdentifier("lyrics.import").disabled(text.isEmpty)
            }
            .frame(maxWidth: 680, alignment: .leading).padding()
        }
        .onAppear { query = client.player?.current?.track.title ?? "" }
    }
}
