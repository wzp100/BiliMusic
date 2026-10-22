import SwiftUI

#if canImport(UIKit)
import UIKit
typealias PlatformImage = UIImage
#else
import AppKit
typealias PlatformImage = NSImage
#endif

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255,
            opacity: alpha
        )
    }
}

/// 设计令牌。数值对齐 Electron 端 `src/styles/index.css` 的 CSS 变量，
/// 保证两端视觉语言一致（B站粉主色 + Apple Music 质感）。
enum BiliTheme {
    // 品牌色
    static let primary = Color(hex: 0xFB7299)
    static let primaryHover = Color(hex: 0xE8547A)
    static let accent = Color(hex: 0x00AEEC)
    static let secondary = Color(hex: 0x7C5CFC)
    static let destructive = Color(hex: 0xF53F3F)

    static let cornerSmall: CGFloat = 6
    static let cornerMedium: CGFloat = 10
    static let cornerLarge: CGFloat = 16
    static let cornerXL: CGFloat = 24

    /// 封面在展开播放页的最大边长。
    static let artworkMaxSide: CGFloat = 420
}

/// Hero 区域的渐变色调，对应 `am-hero--pink/blue/purple/red`。
enum HeroTone: String, CaseIterable {
    case pink, blue, purple, red

    var colors: [Color] {
        switch self {
        case .pink:
            [Color(hex: 0xFB7299), Color(hex: 0xFF9EC1), Color(hex: 0x7C5CFC)]
        case .blue:
            [Color(hex: 0x00AEEC), Color(hex: 0x6FD3FF), Color(hex: 0x3B6BFF)]
        case .purple:
            [Color(hex: 0x7C5CFC), Color(hex: 0xB08CFF), Color(hex: 0xFB7299)]
        case .red:
            [Color(hex: 0xF53F3F), Color(hex: 0xFF8A6B), Color(hex: 0xFB7299)]
        }
    }

    var gradient: LinearGradient {
        LinearGradient(colors: colors, startPoint: .topLeading, endPoint: .bottomTrailing)
    }
}

// MARK: - 玻璃材质

/// 液态玻璃容器。
///
/// 系统在 iOS 26 / macOS 26 引入 Liquid Glass 后，这里直接使用原生
/// `glassEffect`，而不是自绘 `Material`：只有原生实现才会得到真实的光线
/// 折射、边缘高光、以及与相邻玻璃元素合并/形变的联动效果。
struct GlassSurface: ViewModifier {
    var cornerRadius: CGFloat = BiliTheme.cornerLarge
    var tint: Color?
    var interactive = false

    func body(content: Content) -> some View {
        content.glassEffect(
            {
                var glass = Glass.regular
                if let tint { glass = glass.tint(tint) }
                if interactive { glass = glass.interactive() }
                return glass
            }(),
            in: .rect(cornerRadius: cornerRadius)
        )
    }
}

extension View {
    /// 应用液态玻璃背景。
    func glassSurface(
        cornerRadius: CGFloat = BiliTheme.cornerLarge,
        tint: Color? = nil,
        interactive: Bool = false
    ) -> some View {
        modifier(GlassSurface(cornerRadius: cornerRadius, tint: tint, interactive: interactive))
    }
}

// MARK: - 动效

enum Motion {
    /// 与 Electron 端 framer-motion 弹簧参数接近（stiffness 420 / damping 32）。
    static let spring = Animation.spring(response: 0.34, dampingFraction: 0.78)
    static let snappy = Animation.spring(response: 0.26, dampingFraction: 0.82)
    static let gentle = Animation.spring(response: 0.45, dampingFraction: 0.86)
    static let page = Animation.easeOut(duration: 0.34)
}

// MARK: - 复用组件

/// 封面缩略图，带占位与加载失败兜底。
struct ArtworkView: View {
    let url: String
    var size: CGFloat
    var cornerRadius: CGFloat = 8
    var showsShadow = true

    var body: some View {
        AsyncImage(url: URL(string: url)) { phase in
            switch phase {
            case .success(let image):
                image.resizable().scaledToFill()
            case .failure:
                placeholder
            case .empty:
                placeholder.overlay {
                    ProgressView().controlSize(.small)
                }
            @unknown default:
                placeholder
            }
        }
        .frame(width: size, height: size)
        .clipShape(.rect(cornerRadius: cornerRadius))
        .overlay {
            RoundedRectangle(cornerRadius: cornerRadius)
                .strokeBorder(.white.opacity(0.14), lineWidth: 0.5)
        }
        .shadow(color: .black.opacity(showsShadow ? 0.16 : 0), radius: size * 0.06, y: size * 0.03)
    }

    private var placeholder: some View {
        LinearGradient(
            colors: [BiliTheme.primary.opacity(0.35), BiliTheme.secondary.opacity(0.28)],
            startPoint: .topLeading,
            endPoint: .bottomTrailing
        )
        .overlay {
            Image(systemName: "music.note")
                .font(.system(size: size * 0.3, weight: .semibold))
                .foregroundStyle(.white.opacity(0.85))
        }
    }
}

/// 播放中的均衡器指示器，替代列表里的序号。
struct EqualizerIndicator: View {
    @State private var phase = false
    var color: Color = BiliTheme.primary

    var body: some View {
        HStack(alignment: .bottom, spacing: 2) {
            ForEach(0..<3, id: \.self) { index in
                Capsule()
                    .fill(color)
                    .frame(width: 2.5)
                    .frame(height: phase ? heights[index].1 : heights[index].0)
                    .animation(
                        .easeInOut(duration: 0.45)
                        .repeatForever(autoreverses: true)
                        .delay(Double(index) * 0.12),
                        value: phase
                    )
            }
        }
        .frame(height: 14, alignment: .bottom)
        .onAppear { phase = true }
    }

    private var heights: [(CGFloat, CGFloat)] {
        [(5, 14), (11, 6), (7, 13)]
    }
}

/// 主操作按钮（播放全部 / 播放推荐）。
struct ActionButton: View {
    enum Tone {
        case primary, subtle, danger

        var background: AnyShapeStyle {
            switch self {
            case .primary: AnyShapeStyle(BiliTheme.primary)
            case .subtle: AnyShapeStyle(.ultraThinMaterial)
            case .danger: AnyShapeStyle(BiliTheme.destructive)
            }
        }

        var foreground: Color {
            switch self {
            case .primary, .danger: .white
            case .subtle: .primary
            }
        }
    }

    let title: String
    var systemImage: String?
    var tone: Tone = .primary
    var disabled = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 7) {
                if let systemImage {
                    Image(systemName: systemImage)
                        .font(.system(size: 14, weight: .semibold))
                }
                Text(title)
                    .font(.system(size: 14, weight: .semibold))
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 10)
            .foregroundStyle(tone.foreground)
            .background(tone.background, in: .capsule)
            .overlay {
                if tone == .subtle {
                    Capsule().strokeBorder(.primary.opacity(0.18), lineWidth: 0.5)
                }
            }
        }
        .buttonStyle(.plain)
        .disabled(disabled)
        .opacity(disabled ? 0.5 : 1)
    }
}

/// 页面区块标题。
struct SectionHeader: View {
    let title: String
    var systemImage: String?

    var body: some View {
        HStack(spacing: 9) {
            if let systemImage {
                Image(systemName: systemImage)
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(BiliTheme.primary)
            }
            Text(title)
                .font(.system(size: 20, weight: .bold))
            Spacer(minLength: 0)
        }
    }
}

/// 空状态占位。
struct EmptyStateView: View {
    var systemImage = "music.note"
    let title: String
    let message: String

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: systemImage)
                .font(.system(size: 38, weight: .light))
                .foregroundStyle(BiliTheme.primary.opacity(0.75))
            Text(title)
                .font(.system(size: 17, weight: .semibold))
            Text(message)
                .font(.system(size: 13))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 54)
        .padding(.horizontal, 24)
    }
}

/// 播放栏上的圆形玻璃控制键。
struct GlassIconButton: View {
    let systemImage: String
    var active = false
    var size: CGFloat = 34
    var help: String?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: size * 0.42, weight: .semibold))
                .foregroundStyle(active ? BiliTheme.primary : Color.primary)
                .frame(width: size, height: size)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .glassSurface(cornerRadius: size / 2, interactive: true)
        .help(help ?? "")
    }
}

/// 统一的横向歌曲行（列表页复用）。
struct TrackRow<Trailing: View>: View {
    let track: Track
    var index: Int?
    var isCurrent = false
    var isPlaying = false
    var showsDuration = true
    @ViewBuilder var trailing: Trailing
    let onPlay: () -> Void
    var onPreload: (() -> Void)? = nil

    @State private var isHovering = false

    var body: some View {
        Button(action: onPlay) {
            HStack(spacing: 12) {
                if let index {
                    Group {
                        if isCurrent && isPlaying {
                            EqualizerIndicator()
                        } else {
                            Text("\(index)")
                                .font(.system(size: 13, weight: .medium).monospacedDigit())
                                .foregroundStyle(isCurrent ? BiliTheme.primary : .secondary)
                        }
                    }
                    .frame(width: 22)
                }

                ZStack {
                    ArtworkView(url: track.coverUrl, size: 42, cornerRadius: 7, showsShadow: false)
                    if isHovering {
                        RoundedRectangle(cornerRadius: 7)
                            .fill(.black.opacity(0.35))
                        Image(systemName: "play.fill")
                            .font(.system(size: 14))
                            .foregroundStyle(.white)
                    }
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(track.title)
                        .font(.system(size: 14, weight: isCurrent ? .semibold : .regular))
                        .foregroundStyle(isCurrent ? BiliTheme.primary : .primary)
                        .lineLimit(1)
                    HStack(spacing: 5) {
                        Text(track.artist)
                            .lineLimit(1)
                        if let album = track.albumTitle, !album.isEmpty {
                            Text("·")
                            Text(album).lineLimit(1)
                        }
                    }
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                }

                Spacer(minLength: 8)

                if showsDuration, track.duration > 0 {
                    Text(track.duration.trackTimecode)
                        .font(.system(size: 12).monospacedDigit())
                        .foregroundStyle(.tertiary)
                }

                trailing
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .onAppear {
            if let onPreload { onPreload() }
        }
        .background {
            RoundedRectangle(cornerRadius: BiliTheme.cornerMedium)
                .fill(isHovering ? Color.primary.opacity(0.06) : .clear)
        }
        .onHover { isHovering = $0 }
    }
}

extension TrackRow where Trailing == LikeButton {
    init(
        track: Track,
        index: Int? = nil,
        isCurrent: Bool = false,
        isPlaying: Bool = false,
        showsDuration: Bool = true,
        onPlay: @escaping () -> Void,
        onPreload: (() -> Void)? = nil
    ) {
        self.track = track
        self.index = index
        self.isCurrent = isCurrent
        self.isPlaying = isPlaying
        self.showsDuration = showsDuration
        self.trailing = LikeButton(track: track)
        self.onPlay = onPlay
        self.onPreload = onPreload
    }
}

/// 喜欢按钮。直接读写本地资料库，通过通知让列表刷新。
struct LikeButton: View {
    let track: Track
    var size: CGFloat = 14
    @State private var liked: Bool

    init(track: Track, size: CGFloat = 14) {
        self.track = track
        self.size = size
        _liked = State(initialValue: LibraryStore.isFavorite(id: track.id) || track.isLiked)
    }

    var body: some View {
        Button {
            LibraryStore.toggleFavorite(track)
            liked = LibraryStore.isFavorite(id: track.id)
        } label: {
            Image(systemName: liked ? "heart.fill" : "heart")
                .font(.system(size: size, weight: .medium))
                .foregroundStyle(liked ? BiliTheme.primary : .secondary)
                .contentTransition(.symbolEffect(.replace))
                .frame(width: size * 2, height: size * 2)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .onReceive(NotificationCenter.default.publisher(for: .biliFavoritesChanged)) { _ in
            liked = LibraryStore.isFavorite(id: track.id)
        }
    }
}
