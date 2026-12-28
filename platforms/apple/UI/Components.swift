import SwiftUI

typealias Palette = AppleTheme

struct IconAction: View {
    let id: String
    let symbol: String
    let title: String
    let active: Bool
    let action: () -> Void

    init(_ id: String, _ symbol: String, _ title: String, active: Bool = false, action: @escaping () -> Void) {
        self.id = id
        self.symbol = symbol
        self.title = title
        self.active = active
        self.action = action
    }
    var body: some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(.title3, weight: .medium))
                .frame(minWidth: 40, minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(active ? Color.accentColor : Color.primary)
        .accessibilityLabel(title).accessibilityValue(active ? "on" : "off")
        .accessibilityIdentifier(id).help(title)
    }
}

struct Pill: View {
    let id: String
    let title: String
    let active: Bool
    let action: () -> Void

    init(_ id: String, _ title: String, _ active: Bool = false, action: @escaping () -> Void) {
        self.id = id
        self.title = title
        self.active = active
        self.action = action
    }
    var body: some View {
        Button(action: action) {
            Text(title).font(.subheadline.weight(.semibold)).lineLimit(1).fixedSize()
                .padding(.horizontal, 15).padding(.vertical, 9)
                .foregroundStyle(active ? Color.accentColor : Color.primary)
                .background(active ? Color.accentColor.opacity(0.13) : Color.secondary.opacity(0.09), in: Capsule())
                .frame(minHeight: 44).contentShape(Rectangle())
        }
        .accessibilityValue(active ? "on" : "off").accessibilityIdentifier(id)
        .buttonStyle(.plain)
    }
}

struct Chips<Content: View>: View {
    @ViewBuilder let content: () -> Content
    private var row: some View {
        HStack(spacing: Palette.spacingSmall) { content() }
    }
    var body: some View {
        // A short row needs no nested scroll area. It can otherwise intercept
        // attempts to reveal an off-screen button in the vertical page.
        ViewThatFits(in: .horizontal) {
            row.fixedSize(horizontal: true, vertical: false)
            ScrollView(.horizontal, showsIndicators: false) { row }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct Cover: View {
    let url: String
    var edge: CGFloat = 52
    var body: some View {
        ZStack {
            LinearGradient(colors: [Palette.colorPrimary, Palette.colorSecondary], startPoint: .topLeading, endPoint: .bottomTrailing)
            Image(systemName: "music.note").font(.system(size: edge * 0.4, weight: .bold))
                .foregroundStyle(.white.opacity(0.85))
            if !url.isEmpty, let source = URL(string: url), source.scheme == "https" {
                AsyncImage(url: source) { result in
                    if let art = result.image { art.resizable().scaledToFill() }
                }
                .frame(width: edge, height: edge)
            }
        }
        .frame(width: edge, height: edge)
        .clipShape(RoundedRectangle(cornerRadius: edge > 110 ? Palette.radiusExtraLarge : Palette.radiusMedium))
        .accessibilityHidden(true)
    }
}

struct Caption: View {
    let title: String
    let detail: String
    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title).font(.headline).lineLimit(1)
            if !detail.isEmpty { Text(detail).font(.subheadline).foregroundStyle(.secondary).lineLimit(1) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

struct Heading: View {
    let title: String
    init(_ title: String) { self.title = title }
    var body: some View {
        Text(title).font(.largeTitle.bold()).frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
    }
}

struct FormField: View {
    let id: String
    let title: String
    @Binding var text: String
    var secret = false
    var body: some View {
        Group {
            if secret { SecureField(title, text: $text) }
            else { TextField(title, text: $text) }
        }
        .textFieldStyle(.roundedBorder)
        .accessibilityIdentifier(id).accessibilityLabel(title)
        .autocorrectionDisabled()
        #if os(iOS)
        .textInputAutocapitalization(.never)
        #endif
    }
}
