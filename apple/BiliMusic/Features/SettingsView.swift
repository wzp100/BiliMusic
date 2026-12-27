import SwiftUI

/// 设置页：外观、侧边栏、播放、歌词、下载与账号。
struct SettingsView: View {
    @EnvironmentObject private var app: AppState
    @EnvironmentObject private var auth: AuthController
    @EnvironmentObject private var player: PlayerController
    @EnvironmentObject private var sync: SyncController

    @State private var davURL = ""
    @State private var davUsername = ""
    @State private var davPassword = ""
    @State private var showPassword = false
    @State private var syncBusy = false
    @State private var syncMessage = ""

    var body: some View {
        PageShell(maxWidth: 780) {
            VStack(alignment: .leading, spacing: 7) {
                Text("Preferences")
                    .font(.system(size: 11, weight: .bold))
                    .tracking(1.5)
                    .foregroundStyle(.secondary)
                Text("设置")
                    .font(.system(size: 34, weight: .heavy, design: .rounded))
            }

            settingsCard(title: "外观", symbol: "paintpalette.fill") {
                row("主题") {
                    Picker("", selection: Binding(
                        get: { app.settings.theme },
                        set: { value in app.updateSettings { $0.theme = value } }
                    )) {
                        ForEach(ThemeMode.allCases, id: \.self) { mode in
                            Text(mode.label).tag(mode)
                        }
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                    .frame(width: 260)
                }

                #if os(macOS)
                Divider().opacity(0.4)

                row("侧边栏") {
                    Picker("", selection: Binding(
                        get: { app.settings.sidebarState },
                        set: { value in app.updateSettings { $0.sidebarState = value } }
                    )) {
                        ForEach(SidebarState.allCases, id: \.self) { state in
                            Text(state.label).tag(state)
                        }
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                    .frame(width: 260)
                }
                #endif
            }

            settingsCard(title: "播放", symbol: "play.circle.fill") {
                row("播放音质", subtitle: "B站音源会按可用流的最高带宽选择") {
                    Picker("", selection: Binding(
                        get: { app.settings.playQuality },
                        set: { value in app.updateSettings { $0.playQuality = value } }
                    )) {
                        ForEach(AudioQuality.allCases, id: \.self) { quality in
                            Text(quality.rawValue).tag(quality)
                        }
                    }
                    .labelsHidden()
                    .frame(width: 140)
                }

                Divider().opacity(0.4)

                row("自动播放", subtitle: "打开 App 时恢复队列但不主动出声") {
                    Toggle("", isOn: Binding(
                        get: { app.settings.autoPlay },
                        set: { value in app.updateSettings { $0.autoPlay = value } }
                    ))
                    .labelsHidden()
                    .toggleStyle(.switch)
                }

                Divider().opacity(0.4)

                row("显示歌词", subtitle: "在播放页展示同步歌词") {
                    Toggle("", isOn: Binding(
                        get: { app.settings.showLyrics },
                        set: { value in app.updateSettings { $0.showLyrics = value } }
                    ))
                    .labelsHidden()
                    .toggleStyle(.switch)
                }
            }

            settingsCard(title: "下载", symbol: "arrow.down.circle.fill") {
                row("下载音质") {
                    Picker("", selection: Binding(
                        get: { app.settings.downloadQuality },
                        set: { value in app.updateSettings { $0.downloadQuality = value } }
                    )) {
                        ForEach(AudioQuality.allCases, id: \.self) { quality in
                            Text(quality.rawValue).tag(quality)
                        }
                    }
                    .labelsHidden()
                    .frame(width: 140)
                }

                #if os(macOS)
                Divider().opacity(0.4)
                row(
                    "下载目录",
                    subtitle: app.settings.downloadDir.isEmpty
                        ? "默认：\(DownloadManager.defaultDirectoryURL.path)"
                        : app.settings.downloadDir
                ) {
                    HStack(spacing: 8) {
                        Button("选择…") { chooseDownloadDirectory() }
                        if !app.settings.downloadDir.isEmpty {
                            Button("恢复默认") {
                                app.updateSettings { $0.downloadDir = "" }
                            }
                        }
                    }
                }
                #endif
            }

            #if os(iOS)
            settingsCard(title: "下载目录", symbol: "folder.fill") {
                VStack(alignment: .leading, spacing: 8) {
                    Text("下载文件保存在应用沙盒的 Documents/BiliMusic 目录。")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                    Text("系统允许用户在“文件”App 中管理该目录。")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 12)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            #endif

            settingsCard(title: "WebDAV 同步", symbol: "arrow.triangle.2.circlepath") {
                VStack(alignment: .leading, spacing: 9) {
                    Text("同步歌单与「我喜欢」，兼容 Electron 版的 bilimusic/sync.json。")
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)

                    HStack(spacing: 10) {
                        TextField("https://dav.example.com/dav", text: $davURL)
                            .textFieldStyle(.roundedBorder)
                        TextField("用户名", text: $davUsername)
                            .textFieldStyle(.roundedBorder)
                            .frame(width: 150)
                    }

                    HStack(spacing: 10) {
                        Group {
                            if showPassword {
                                TextField(
                                    sync.config.password.isEmpty ? "密码 / 应用密码" : "留空沿用已保存密码",
                                    text: $davPassword
                                )
                            } else {
                                SecureField(
                                    sync.config.password.isEmpty ? "密码 / 应用密码" : "留空沿用已保存密码",
                                    text: $davPassword
                                )
                            }
                        }
                        .textFieldStyle(.roundedBorder)

                        Button {
                            showPassword.toggle()
                        } label: {
                            Image(systemName: showPassword ? "eye.slash" : "eye")
                        }
                        .buttonStyle(.plain)
                        .help(showPassword ? "隐藏密码" : "显示密码")

                        Button("保存") { _ = saveWebDAV() }
                            .buttonStyle(.borderedProminent)
                            .tint(BiliTheme.primary)
                        Button("测试连接") { testWebDAV() }
                            .buttonStyle(.bordered)
                    }

                    HStack(spacing: 10) {
                        Button("双向合并") { runSync(.bidirectional) }
                        Button("上传覆盖") { runSync(.upload) }
                        Button("下载覆盖") { runSync(.download) }
                        if sync.isConfigured {
                            Button("清除配置", role: .destructive) {
                                sync.clearConfig()
                                davURL = ""
                                davUsername = ""
                                davPassword = ""
                                syncMessage = "已清除 WebDAV 配置和钥匙串密码"
                            }
                        }
                    }
                    .buttonStyle(.bordered)
                    .disabled(syncBusy || !sync.isConfigured)

                    HStack(spacing: 8) {
                        if syncBusy {
                            ProgressView().controlSize(.small)
                        }
                        Text(syncStatusText)
                            .font(.system(size: 11.5))
                            .foregroundStyle(
                                sync.lastError == nil ? Color.secondary : Color.orange
                            )
                            .lineLimit(2)
                        Spacer()
                        if let lastSync = formattedLastSync {
                            Text("上次同步：\(lastSync)")
                                .font(.system(size: 11))
                                .foregroundStyle(.tertiary)
                        }
                    }
                }
                .padding(.vertical, 12)

                Divider().opacity(0.4)

                row("自动同步", subtitle: "启动、资料库改动后及每 15 分钟自动双向合并") {
                    Toggle("", isOn: Binding(
                        get: { app.settings.autoSync },
                        set: { value in app.updateSettings { $0.autoSync = value } }
                    ))
                    .labelsHidden()
                    .toggleStyle(.switch)
                }
            }

            settingsCard(title: "账号", symbol: "person.crop.circle.fill") {
                HStack(spacing: 14) {
                    ArtworkView(
                        url: auth.avatar,
                        size: 48,
                        cornerRadius: 24,
                        showsShadow: false
                    )
                    VStack(alignment: .leading, spacing: 2) {
                        Text(auth.username)
                            .font(.system(size: 14, weight: .semibold))
                        Text(auth.isLoggedIn ? "已连接 Bilibili" : "未登录")
                            .font(.system(size: 11.5))
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    if auth.isLoggedIn {
                        Button("退出登录") { auth.logout() }
                            .buttonStyle(.bordered)
                    } else {
                        Button("扫码登录") { auth.showLogin = true }
                            .buttonStyle(.borderedProminent)
                            .tint(BiliTheme.primary)
                    }
                }
            }

            settingsCard(title: "关于", symbol: "info.circle.fill") {
                row("BiliMusic", subtitle: "把 Bilibili 变成精致的音乐资料库") {
                    Text(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "—")
                        .foregroundStyle(.secondary)
                }
                Divider().opacity(0.4)
                row("平台", subtitle: "原生 SwiftUI · Liquid Glass") {
                    Text(platformName).foregroundStyle(.secondary)
                }
            }

            settingsCard(title: "播放性能", symbol: "gauge.with.needle") {
                PlaybackPerformancePanel()
                    .padding(.vertical, 12)
            }

            #if os(iOS)
            Button {
                if let url = URL(string: UIApplication.openSettingsURLString) {
                    UIApplication.shared.open(url)
                }
            } label: {
                Label("打开系统设置", systemImage: "gearshape")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            #endif
        }
        .onAppear(perform: loadWebDAVFields)
        .onReceive(NotificationCenter.default.publisher(for: .biliSyncChanged)) { _ in
            if davURL.isEmpty && davUsername.isEmpty {
                loadWebDAVFields()
            }
        }
    }

    private var platformName: String {
        #if os(macOS)
        "macOS 27"
        #else
        "iOS 27"
        #endif
    }

    private func chooseDownloadDirectory() {
        #if os(macOS)
        let panel = NSOpenPanel()
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.allowsMultipleSelection = false
        if panel.runModal() == .OK, let url = panel.url {
            app.updateSettings { $0.downloadDir = url.path }
        }
        #endif
    }

    private func loadWebDAVFields() {
        davURL = sync.config.url
        davUsername = sync.config.username
        // 密码不回显；输入框为空表示沿用钥匙串里的密码。
        davPassword = ""
    }

    private func saveWebDAV() -> Bool {
        syncMessage = ""
        guard !davURL.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !davUsername.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            syncMessage = "请填写 WebDAV 地址和用户名"
            return false
        }
        let warning = sync.saveConfig(WebDAVConfig(
            url: davURL,
            username: davUsername,
            password: davPassword
        ))
        davPassword = ""
        if let warning {
            syncMessage = warning
            return false
        }
        syncMessage = "配置已保存，密码已写入 macOS 钥匙串"
        return true
    }

    private func testWebDAV() {
        guard saveWebDAV() else { return }
        syncBusy = true
        syncMessage = "正在测试连接…"
        Task {
            let error = await sync.testConnection()
            syncBusy = false
            syncMessage = error ?? "连接成功"
        }
    }

    private func runSync(_ direction: SyncDirection) {
        syncBusy = true
        syncMessage = direction == .bidirectional
            ? "正在双向合并…"
            : (direction == .upload ? "正在上传…" : "正在下载…")
        Task {
            syncMessage = await sync.run(direction)
            syncBusy = false
        }
    }

    private var syncStatusText: String {
        if !syncMessage.isEmpty { return syncMessage }
        if let error = sync.lastError, !error.isEmpty { return error }
        if let message = sync.lastMessage, !message.isEmpty { return message }
        return sync.isConfigured ? "已配置 WebDAV" : "尚未配置 WebDAV"
    }

    private var formattedLastSync: String? {
        guard !sync.lastSync.isEmpty else { return nil }
        guard let date = ISO8601DateFormatter().date(from: sync.lastSync) else {
            return sync.lastSync
        }
        let formatter = DateFormatter()
        formatter.dateFormat = "M月d日 HH:mm"
        formatter.locale = Locale(identifier: "zh_CN")
        return formatter.string(from: date)
    }

    private func settingsCard<Content: View>(
        title: String,
        symbol: String,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Image(systemName: symbol)
                    .foregroundStyle(BiliTheme.primary)
                Text(title)
                    .font(.system(size: 13, weight: .semibold))
                Spacer()
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)

            Divider().opacity(0.35)

            VStack(spacing: 0) {
                content()
            }
            .padding(.horizontal, 16)
        }
        .glassSurface(cornerRadius: 16)
    }

    private func row<Content: View>(
        _ title: String,
        subtitle: String? = nil,
        @ViewBuilder content: () -> Content
    ) -> some View {
        HStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: 13))
                if let subtitle {
                    Text(subtitle)
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 12)
            content()
        }
        .padding(.vertical, 11)
    }
}

/// 起播链路指标。第一阶段只保留最近 20 次样本，便于真机判断缓冲瓶颈。
struct PlaybackPerformancePanel: View {
    @StateObject private var recorder = PlaybackLatencyRecorder.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            metricRow(title: "最近一次", value: latestText)
            metricRow(title: "最近 10 次平均", value: averageText)

            HStack {
                Spacer()
                Button("清除样本") { recorder.clear() }
                    .buttonStyle(.bordered)
                    .disabled(recorder.samples.isEmpty)
            }
        }
    }

    private var latestText: String {
        guard let sample = recorder.latest else { return "播放一首歌后记录" }
        return sampleText(sample)
    }

    private var averageText: String {
        let average = recorder.last10Average
        guard average.resolve != nil || average.ready != nil || average.firstProgress != nil else {
            return "暂无样本"
        }
        return "解析 \(format(average.resolve)) · Ready \(format(average.ready)) · 首进度 \(format(average.firstProgress))"
    }

    private func sampleText(_ sample: PlaybackLatencySample) -> String {
        "\(sample.sourceType) · 解析 \(format(sample.resolveMillis)) · Ready \(format(sample.readyMillis)) · 首进度 \(format(sample.firstProgressMillis))"
    }

    private func format(_ value: Int?) -> String {
        value.map { "\($0) ms" } ?? "--"
    }

    private func metricRow(title: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.system(size: 13))
            Text(value)
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
                .lineLimit(2)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// 扫码登录弹窗。二维码由 B站返回的 URL 本地生成，无需外网图片服务。
struct LoginSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var auth: AuthController
    @StateObject private var qr = QRLoginController()

    var body: some View {
        VStack(spacing: 18) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("扫码登录 Bilibili")
                        .font(.system(size: 18, weight: .bold))
                    Text("使用哔哩哔哩 App 扫描二维码")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    qr.cancel()
                    dismiss()
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 18))
                        .foregroundStyle(.tertiary)
                }
                .buttonStyle(.plain)
            }

            ZStack {
                RoundedRectangle(cornerRadius: 16)
                    .fill(.white)
                    .frame(width: 232, height: 232)

                if let image = qrImage {
                    Image(platformImage: image)
                        .interpolation(.none)
                        .resizable()
                        .frame(width: 200, height: 200)
                } else {
                    ProgressView()
                }

                if qr.phase == .expired || isFailure {
                    RoundedRectangle(cornerRadius: 16)
                        .fill(.black.opacity(0.62))
                        .frame(width: 232, height: 232)
                    VStack(spacing: 10) {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 24, weight: .semibold))
                        Text(qr.phase == .expired ? "二维码已过期" : "加载失败")
                            .font(.system(size: 13, weight: .semibold))
                        Button("刷新") { qr.start() }
                            .buttonStyle(.borderedProminent)
                            .tint(BiliTheme.primary)
                    }
                    .foregroundStyle(.white)
                }

                if qr.phase == .scanned {
                    RoundedRectangle(cornerRadius: 16)
                        .fill(.black.opacity(0.55))
                        .frame(width: 232, height: 232)
                    VStack(spacing: 8) {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 28))
                            .foregroundStyle(.green)
                        Text("已扫码，请在手机上确认")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(.white)
                    }
                }
            }
            .overlay {
                RoundedRectangle(cornerRadius: 16)
                    .strokeBorder(.white.opacity(0.14), lineWidth: 0.6)
            }

            Text(statusText)
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .frame(height: 32)
        }
        .padding(24)
        .frame(width: 340)
        .onAppear {
            qr.onSuccess = {
                Task {
                    await auth.refresh()
                    dismiss()
                }
            }
            qr.start()
        }
        .onDisappear { qr.cancel() }
    }

    private var isFailure: Bool {
        if case .failed = qr.phase { return true }
        return false
    }

    private var statusText: String {
        switch qr.phase {
        case .loading: "正在生成二维码…"
        case .waiting: "等待扫码"
        case .scanned: "已扫码，请在手机上确认登录"
        case .expired: "二维码已过期，请刷新"
        case .succeeded: "登录成功"
        case .failed(let message): message
        }
    }

    private var qrImage: PlatformImage? {
        guard !qr.qrCodeURL.isEmpty else { return nil }
        return QRCodeRenderer.image(from: qr.qrCodeURL, size: 200)
    }
}

extension Image {
    init(platformImage: PlatformImage) {
        #if os(macOS)
        self.init(nsImage: platformImage)
        #else
        self.init(uiImage: platformImage)
        #endif
    }
}
