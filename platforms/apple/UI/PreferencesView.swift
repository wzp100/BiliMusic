import SwiftUI
import UniformTypeIdentifiers

struct PreferencesView: View {
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    @State private var chooseFolder = false
    var body: some View {
        ScrollView {
            if let options = client.settings {
                VStack(alignment: .leading, spacing: Palette.spacingMedium) {
                    Heading("设置")
                    section("外观")
                    Chips {
                        Pill("settings.theme.system", "系统", options.theme == .system) { client.change { $0.theme = .system } }
                        Pill("settings.theme.light", "浅色", options.theme == .light) { client.change { $0.theme = .light } }
                        Pill("settings.theme", "深色", options.theme == .dark) { client.change { $0.theme = .dark } }
                    }
                    Text("宽屏侧栏").font(.subheadline)
                    Chips {
                        Pill("sidebar.auto", "自动", options.sidebarState == .auto) { client.change { $0.sidebarState = .auto } }
                        Pill("sidebar.expanded", "展开", options.sidebarState == .expanded) { client.change { $0.sidebarState = .expanded } }
                        Pill("settings.sidebar", "折叠", options.sidebarState == .collapsed) { client.change { $0.sidebarState = .collapsed } }
                    }
                    section("播放音质")
                    quality("settings.quality", options.playQuality) { value in client.change { $0.playQuality = value } }
                    Toggle("启动时继续播放", isOn: binding(\.autoPlay)).accessibilityIdentifier("settings.autoplay")
                    Toggle("显示歌词", isOn: binding(\.showLyrics)).accessibilityIdentifier("settings.lyrics")
                    section("下载音质与目录")
                    quality("settings.download", options.downloadQuality) { value in client.change { $0.downloadQuality = value } }
                    Text(options.downloadDir.isEmpty ? "应用存储 · Downloads" : options.downloadDir)
                        .accessibilityIdentifier("dir.value")
                        .font(.caption).foregroundStyle(.secondary)
                    Chips {
                        Pill("dir.default", "默认目录", options.downloadDir.isEmpty) { client.change { $0.downloadDir = "" } }
                        Pill("download.directory", "离线音乐", options.downloadDir.hasSuffix("OfflineMusic")) {
                            client.send(.useMusicFolder)
                        }
                        #if os(macOS)
                        Pill("dir.external", "选择目录") { chooseFolder = true }
                        #else
                        Pill("dir.external", "应用文稿目录", !options.downloadDir.isEmpty) {
                            if let path = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first {
                                client.change { $0.downloadDir = path.appendingPathComponent("Downloads").path }
                            }
                        }
                        #endif
                    }
                    Pill("download.move", "迁移已有下载到当前目录") {
                        nav.confirm("将本应用下载的音频迁移到当前目录？不会改动旧版文件。") { client.send(.moveDownloads) }
                    }
                    section("资料库")
                    LibraryTransfer()
                    section("B 站账号")
                    AccountView()
                    section("WebDAV 同步")
                    SyncView()
                    Toggle("自动同步", isOn: binding(\.autoSync)).accessibilityIdentifier("settings.autosync")
                    if let info = client.version {
                        section("关于 BiliMusic")
                        Text("当前版本  v" + info.installed).accessibilityIdentifier("version.installed")
                        Chips {
                            Pill("settings.update", "检查更新") { client.send(.checkRelease) }
                            if let project = URL(string: info.project) { Link("关于项目", destination: project) }
                            if let releases = URL(string: info.releases) { Link("发行说明", destination: releases) }
                        }
                        if let latest = info.latest {
                            Text((info.updateAvailable ? "发现新版本  v" : "最新发布  v") + latest)
                                .accessibilityIdentifier("version.latest")
                        }
                    }
                }
                .toggleStyle(.switch)
                .frame(maxWidth: 680, alignment: .leading)
                .padding(Palette.spacingMedium).padding(.bottom, 30)
                .fileImporter(isPresented: $chooseFolder, allowedContentTypes: [.folder]) { result in
                    if case .success(let directory) = result { client.change { $0.downloadDir = directory.path } }
                }
            }
        }
        #if os(iOS)
        .scrollDismissesKeyboard(.interactively)
        #endif
    }

    private func section(_ title: String) -> some View {
        Text(title).font(.title3.bold()).padding(.top, 12).accessibilityAddTraits(.isHeader)
    }
    private func binding(_ key: WritableKeyPath<Settings, Bool>) -> Binding<Bool> {
        Binding(get: { client.settings?[keyPath: key] ?? false }, set: { value in client.change { $0[keyPath: key] = value } })
    }
    private func quality(_ id: String, _ value: Quality, _ choose: @escaping (Quality) -> Void) -> some View {
        Chips {
            Pill(id + ".standard", "标准", value == .standard) { choose(.standard) }
            Pill(id + ".high", "高品质", value == .high) { choose(.high) }
            Pill(id, "无损", value == .lossless) { choose(.lossless) }
        }
    }
}

private struct SyncView: View {
    private enum Field { case endpoint, username, password }
    @Environment(MusicClient.self) var client
    @Environment(Navigation.self) var nav
    @FocusState private var focused: Field?
    @State private var url = ""
    @State private var username = ""
    @State private var password = ""
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            FormField(id: "dav.url", title: "HTTPS 目录地址", text: $url)
                .focused($focused, equals: .endpoint)
                #if os(iOS)
                .keyboardType(.URL)
                #endif
            FormField(id: "dav.username", title: "用户名", text: $username)
                .focused($focused, equals: .username)
            FormField(id: "dav.password", title: "应用密码", text: $password, secret: true)
                .focused($focused, equals: .password)
            Chips {
                Pill("sync.configure", "保存配置") {
                    focused = nil
                    client.send(.configureDav(endpoint: url, username: username, password: password))
                    password = ""
                }
                if client.sync?.configured == true {
                    Pill("sync.test", "测试连接") { client.send(.synchronize(mode: .test)) }
                    Pill("sync.clear", "断开") {
                        focused = nil
                        password = ""
                        client.send(.configureDav(endpoint: "", username: "", password: ""))
                    }
                }
            }
            if let state = client.sync, state.configured {
                Text(state.message + "  " + state.lastSync).accessibilityIdentifier("sync.message")
                Chips {
                    Pill("sync.webdav", "双向合并") { client.send(.synchronize(mode: .merge)) }
                    Pill("sync.upload", "上传") {
                        nav.confirm("用本地数据覆盖云端？") { client.send(.synchronize(mode: .upload)) }
                    }
                    Pill("sync.download", "下载") {
                        nav.confirm("用云端数据覆盖本地？") { client.send(.synchronize(mode: .download)) }
                    }
                }.disabled(state.running)
            }
        }
        .submitLabel(.done)
        .onSubmit { focused = nil }
        .onChange(of: client.sync?.endpoint, initial: true) { _, value in url = value ?? "" }
        .onChange(of: client.sync?.username, initial: true) { _, value in username = value ?? "" }
    }
}

private struct LibraryDocument: FileDocument {
    static let readableContentTypes = [UTType.json]
    let bytes: Data
    init(_ text: String) { bytes = Data(text.utf8) }
    init(configuration: ReadConfiguration) throws {
        guard let value = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        bytes = value
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: bytes) }
}

private struct LibraryTransfer: View {
    @Environment(MusicClient.self) var client
    @State private var importing = false
    @State private var saving = false
    @State private var paste = ""
    @State private var input = false
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Chips {
                Pill("library.playlist.import", "导入 JSON") { input.toggle() }
                Pill("library.playlist.export", "导出歌单") { client.send(.exportPlaylists) }
            }
            if input {
                FormField(id: "import.text", title: "粘贴 JSON 或选择文件", text: $paste)
                Chips {
                    Pill("import.apply", "导入") { client.send(.importLibrary(json: paste)); paste = ""; input = false }
                        .disabled(paste.isEmpty)
                    Pill("import.open", "选择文件") { importing = true }
                }
            }
            if let json = client.exported {
                ScrollView {
                    Text(json).font(.caption.monospaced()).textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityIdentifier("export.text")
                }.frame(maxHeight: 120)
                Chips {
                    Pill("export.save", "存储文件") { saving = true }
                    Pill("export.cancel", "关闭") { client.exported = nil }
                }
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json, .plainText]) { result in
            guard case .success(let url) = result else { return }
            Task {
                do {
                    let text = try await Task.detached {
                        let scoped = url.startAccessingSecurityScopedResource()
                        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                        let meta = try url.resourceValues(forKeys: [.fileSizeKey])
                        guard let size = meta.fileSize, size <= 64 * 1024 * 1024 else { throw CocoaError(.fileReadTooLarge) }
                        return try String(contentsOf: url, encoding: .utf8)
                    }.value
                    client.send(.importLibrary(json: text))
                    input = false
                } catch { client.message = "无法读取文件" }
            }
        }
        .fileExporter(isPresented: $saving, document: LibraryDocument(client.exported ?? ""),
                      contentType: .json, defaultFilename: "BiliMusic") { result in
            switch result {
            case .success: client.message = "导出成功"; client.exported = nil
            case .failure: client.message = "无法写入文件"
            }
        }
    }
}
