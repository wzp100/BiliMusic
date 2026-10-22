import SwiftUI

/// 页面外壳：统一滚动、留白与入场动画。
struct PageShell<Content: View>: View {
    var maxWidth: CGFloat = 1120
    @ViewBuilder var content: Content
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @State private var appeared = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 26) {
                content
            }
            .frame(maxWidth: maxWidth, alignment: .leading)
            .padding(.horizontal, horizontalSizeClass == .compact ? 16 : 26)
            .padding(.top, 22)
            .padding(.bottom, 40)
            .frame(maxWidth: .infinity, alignment: .center)
            .opacity(appeared ? 1 : 0)
            .offset(y: appeared ? 0 : 14)
        }
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
        .onAppear {
            withAnimation(Motion.page) { appeared = true }
        }
    }
}

/// 首页式 Hero：封面作为背景虚化，叠加渐变与柔和光斑。
struct MusicHero: View {
    let eyebrow: String
    let title: String
    let subtitle: String
    var image: String?
    var tone: HeroTone = .pink
    var action: AnyView?

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            // 底层：封面模糊放大 + 品牌渐变，避免纯色平面。
            if let image, let url = URL(string: image), !image.isEmpty {
                GeometryReader { proxy in
                    AsyncImage(url: url) { phase in
                        if let loaded = phase.image {
                            loaded.resizable().scaledToFill()
                        } else {
                            tone.gradient
                        }
                    }
                    .frame(width: proxy.size.width, height: proxy.size.height)
                    .clipped()
                }
                .blur(radius: 26)
                .overlay(tone.gradient.opacity(0.82))
            } else {
                tone.gradient
            }

            // 光斑：制造玻璃后方的色彩流动感。
            Circle()
                .fill(.white.opacity(0.28))
                .frame(width: 220, height: 220)
                .blur(radius: 60)
                .offset(x: -60, y: 40)
            Circle()
                .fill(tone.colors.last!.opacity(0.5))
                .frame(width: 260, height: 260)
                .blur(radius: 70)
                .offset(x: 220, y: -80)

            VStack(alignment: .leading, spacing: 9) {
                Text(eyebrow.uppercased())
                    .font(.system(size: 11, weight: .bold))
                    .tracking(1.6)
                    .foregroundStyle(.white.opacity(0.82))
                Text(title)
                    .font(.system(size: 38, weight: .heavy, design: .rounded))
                    .foregroundStyle(.white)
                Text(subtitle)
                    .font(.system(size: 13.5))
                    .foregroundStyle(.white.opacity(0.9))
                    .lineLimit(2)
                    .frame(maxWidth: 560, alignment: .leading)
                if let action {
                    action.padding(.top, 6)
                }
            }
            .padding(28)
        }
        .frame(maxWidth: .infinity)
        .frame(minHeight: 218)
        .clipShape(.rect(cornerRadius: BiliTheme.cornerXL))
        .overlay {
            RoundedRectangle(cornerRadius: BiliTheme.cornerXL)
                .strokeBorder(.white.opacity(0.22), lineWidth: 0.6)
        }
        .shadow(color: tone.colors[0].opacity(0.28), radius: 26, y: 14)
    }
}

/// 封面卡片网格（新歌速递 / 精选推荐）。
struct FeaturedGrid<Content: View>: View {
    @ViewBuilder var content: Content

    private let columns = [GridItem(.adaptive(minimum: 168, maximum: 230), spacing: 18)]

    var body: some View {
        LazyVGrid(columns: columns, spacing: 20) {
            content
        }
    }
}

/// 精选曲目卡片：封面 + 悬浮播放 + 标题。
struct FeaturedTrackCard: View {
    let track: Track
    var index: Int?
    var isCurrent = false
    let onPlay: () -> Void
    var onPreload: (() -> Void)? = nil

    @State private var hovering = false

    var body: some View {
        Button(action: onPlay) {
            VStack(alignment: .leading, spacing: 10) {
                ZStack(alignment: .bottomTrailing) {
                    GeometryReader { proxy in
                        ArtworkView(
                            url: track.coverUrl,
                            size: proxy.size.width,
                            cornerRadius: 12
                        )
                    }
                    .aspectRatio(1, contentMode: .fit)

                    HStack(spacing: 6) {
                        if let index {
                            Text(String(format: "%02d", index))
                                .font(.system(size: 10, weight: .bold).monospacedDigit())
                                .foregroundStyle(.white.opacity(0.9))
                        }
                        if track.duration > 0 {
                            Text(track.duration.trackTimecode)
                                .font(.system(size: 10, weight: .semibold).monospacedDigit())
                                .foregroundStyle(.white.opacity(0.9))
                        }
                    }
                    .padding(.horizontal, 7)
                    .padding(.vertical, 4)
                    .background(.black.opacity(0.42), in: .capsule)
                    .padding(8)

                    Image(systemName: "play.fill")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(.white)
                        .frame(width: 40, height: 40)
                        .glassSurface(cornerRadius: 20, tint: BiliTheme.primary.opacity(0.55), interactive: true)
                        .padding(10)
                        .opacity(hovering ? 1 : 0)
                        .scaleEffect(hovering ? 1 : 0.86)
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text(track.title)
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundStyle(isCurrent ? BiliTheme.primary : .primary)
                        .lineLimit(1)
                    Text(track.artist)
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .onAppear {
            if let onPreload { onPreload() }
        }
        .offset(y: hovering ? -4 : 0)
        .animation(Motion.snappy, value: hovering)
        .onHover { hovering = $0 }
    }
}

/// 分组标题 + 内容。
struct MusicSection<Content: View>: View {
    let title: String
    var systemImage: String?
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            SectionHeader(title: title, systemImage: systemImage)
            content
        }
    }
}

/// 加载态：骨架 + 转圈，避免大片空白。
struct LoadingState: View {
    var label = "正在加载"

    var body: some View {
        VStack(spacing: 12) {
            ProgressView()
                .controlSize(.large)
            Text(label)
                .font(.system(size: 12.5))
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 60)
    }
}

/// 错误态：可重试。
struct ErrorState: View {
    let message: String
    var retry: (() -> Void)?

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: "exclamationmark.triangle")
                .font(.system(size: 30, weight: .light))
                .foregroundStyle(.orange)
            Text("加载失败")
                .font(.system(size: 16, weight: .semibold))
            Text(message)
                .font(.system(size: 12.5))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: 420)
            if let retry {
                ActionButton(title: "重试", systemImage: "arrow.clockwise", tone: .subtle, action: retry)
                    .padding(.top, 4)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 48)
    }
}

/// 顶部悬浮提示（已加入歌单、已加入队列等）。
struct ToastView: View {
    let message: String

    var body: some View {
        Text(message)
            .font(.system(size: 12.5, weight: .medium))
            .padding(.horizontal, 16)
            .padding(.vertical, 9)
            .glassSurface(cornerRadius: 18, tint: BiliTheme.primary.opacity(0.14))
    }
}
