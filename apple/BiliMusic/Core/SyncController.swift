import Foundation
import Combine

struct SyncPayload: Codable, Sendable {
    var app: String = "biliMusic"
    var type: String = "sync"
    var version: Int = 1
    var deviceId: String
    var syncedAt: String
    var playlists: [Playlist]
    var playlistTombstones: [Tombstone]
    var favorites: [Track]
    var favoriteTombstones: [Tombstone]

    private enum CodingKeys: String, CodingKey {
        case app, type, version, deviceId, syncedAt
        case playlists, playlistTombstones, favorites, favoriteTombstones
    }

    init(
        deviceId: String,
        syncedAt: String,
        playlists: [Playlist],
        playlistTombstones: [Tombstone],
        favorites: [Track],
        favoriteTombstones: [Tombstone]
    ) {
        self.deviceId = deviceId
        self.syncedAt = syncedAt
        self.playlists = playlists
        self.playlistTombstones = playlistTombstones
        self.favorites = favorites
        self.favoriteTombstones = favoriteTombstones
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        app = try c.decodeIfPresent(String.self, forKey: .app) ?? "biliMusic"
        type = try c.decodeIfPresent(String.self, forKey: .type) ?? "sync"
        version = try c.decodeIfPresent(Int.self, forKey: .version) ?? 1
        deviceId = try c.decodeIfPresent(String.self, forKey: .deviceId) ?? ""
        syncedAt = try c.decodeIfPresent(String.self, forKey: .syncedAt) ?? ""
        playlists = try c.decodeIfPresent([Playlist].self, forKey: .playlists) ?? []
        playlistTombstones = try c.decodeIfPresent([Tombstone].self, forKey: .playlistTombstones) ?? []
        favorites = try c.decodeIfPresent([Track].self, forKey: .favorites) ?? []
        favoriteTombstones = try c.decodeIfPresent([Tombstone].self, forKey: .favoriteTombstones) ?? []
    }
}

enum SyncDirection: String, CaseIterable, Identifiable {
    case bidirectional, upload, download

    var id: String { rawValue }

    var label: String {
        switch self {
        case .bidirectional: "双向合并"
        case .upload: "以本机覆盖云端"
        case .download: "以云端覆盖本机"
        }
    }
}

/// WebDAV 资料库同步。传输与合并分开，便于测试和复用。
@MainActor
final class SyncController: ObservableObject {
    @Published private(set) var config: WebDAVConfig = WebDAVConfig()
    @Published private(set) var isSyncing = false
    @Published private(set) var lastError: String?
    @Published private(set) var lastSync: String = LibraryStore.lastSync
    @Published private(set) var lastMessage: String?

    private static let configKey = "bilimusic_webdav_config"
    private static let epoch = "1970-01-01T00:00:00.000Z"
    private var debounceTask: Task<Void, Never>?
    private var periodicTask: Task<Void, Never>?
    private var observers: [NSObjectProtocol] = []

    init() {
        loadConfig()
        installAutoSync()
    }

    deinit {
        debounceTask?.cancel()
        periodicTask?.cancel()
        for observer in observers {
            NotificationCenter.default.removeObserver(observer)
        }
    }

    var isConfigured: Bool { config.isConfigured }

    /// 返回需要提示给用户的非致命问题；空密码沿用钥匙串中的旧密码。
    @discardableResult
    func saveConfig(_ next: WebDAVConfig) -> String? {
        var value = next
        value.url = value.url.trimmingCharacters(in: .whitespacesAndNewlines)
        value.username = value.username.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.password.isEmpty {
            value.password = config.password.isEmpty
                ? (WebDAVCredentialStore.read() ?? "")
                : config.password
        }
        config = value
        guard let data = try? JSONEncoder().encode(value) else {
            return "WebDAV 配置编码失败"
        }
        UserDefaults.standard.set(data, forKey: Self.configKey)
        let credentialSaved = value.password.isEmpty || WebDAVCredentialStore.save(value.password)
        NotificationCenter.default.post(name: .biliSyncChanged, object: nil)
        refreshAutoSync()
        return credentialSaved ? nil : "配置已保存，但密码写入钥匙串失败；重启后需重新输入"
    }

    func clearConfig() {
        config = WebDAVConfig()
        UserDefaults.standard.removeObject(forKey: Self.configKey)
        WebDAVCredentialStore.delete()
        lastError = nil
        debounceTask?.cancel()
        periodicTask?.cancel()
        NotificationCenter.default.post(name: .biliSyncChanged, object: nil)
    }

    func testConnection(_ draft: WebDAVConfig? = nil) async -> String? {
        let client = WebDAVClient(config: draft ?? config)
        return await client.testConnection()
    }

    @discardableResult
    func sync(_ direction: SyncDirection = .bidirectional) async -> String? {
        guard config.isConfigured else {
            lastError = WebDAVError.notConfigured.localizedDescription
            return lastError
        }
        guard !isSyncing else { return "同步进行中" }
        isSyncing = true
        lastError = nil
        lastMessage = nil
        defer {
            isSyncing = false
            NotificationCenter.default.post(name: .biliSyncChanged, object: nil)
        }

        let client = WebDAVClient(config: config)
        do {
            switch direction {
            case .bidirectional:
                try await mergeWithRemote(client)
            case .upload:
                try await uploadLocal(client)
            case .download:
                try await replaceLocalWithRemote(client)
            }
            let now = ISO8601DateFormatter().string(from: Date())
            LibraryStore.lastSync = now
            lastSync = now
            lastMessage = direction == .bidirectional
                ? "同步完成"
                : (direction == .upload ? "已上传到云端" : "已从云端覆盖本地")
            NotificationCenter.default.post(
                name: .biliPlaylistsChanged,
                object: self
            )
            NotificationCenter.default.post(
                name: .biliFavoritesChanged,
                object: self
            )
            return nil
        } catch {
            lastError = (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
            return lastError
        }
    }

    func scheduleAutoSync() {
        debounceTask?.cancel()
        guard isConfigured, LibraryStore.settings().autoSync, !isSyncing else { return }
        debounceTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            _ = await self?.sync(.bidirectional)
        }
    }

    func run(_ direction: SyncDirection) async -> String {
        if let error = await sync(direction) {
            return error
        }
        return lastMessage ?? "同步完成"
    }

    private func mergeWithRemote(_ client: WebDAVClient) async throws {
        for _ in 0..<3 {
            let remoteResult = try await client.getSyncFile()
            if remoteResult.status == 401 { throw WebDAVError.authentication }
            if remoteResult.status != 404 && !(200..<300).contains(remoteResult.status) {
                throw WebDAVError.http(remoteResult.status)
            }
            let remote = try parsePayload(remoteResult.content)

            let playlistMerge = SyncMerge.merge(
                local: LibraryStore.playlists(),
                remote: remote?.playlists ?? [],
                localTombstones: LibraryStore.playlistTombstones(),
                remoteTombstones: remote?.playlistTombstones ?? [],
                id: \.id,
                version: \.updatedAt
            )
            let favoriteMerge = SyncMerge.merge(
                local: LibraryStore.favoriteTracks(),
                remote: remote?.favorites ?? [],
                localTombstones: LibraryStore.favoriteTombstones(),
                remoteTombstones: remote?.favoriteTombstones ?? [],
                id: \.id,
                version: { $0.likedAt ?? Self.epoch }
            )

            LibraryStore.saveMergedLibrary(
                playlists: playlistMerge.items,
                favorites: favoriteMerge.items,
                notify: false
            )
            LibraryStore.savePlaylistTombstones(playlistMerge.tombstones)
            LibraryStore.saveFavoriteTombstones(favoriteMerge.tombstones)

            let payload = SyncPayload(
                deviceId: LibraryStore.deviceID,
                syncedAt: ISO8601DateFormatter().string(from: Date()),
                playlists: playlistMerge.items,
                playlistTombstones: playlistMerge.tombstones,
                favorites: favoriteMerge.items,
                favoriteTombstones: favoriteMerge.tombstones
            )
            let put = try await client.putSyncFile(try encode(payload), etag: remoteResult.etag)
            if put.status == 412 { continue }
            if put.status == 401 { throw WebDAVError.authentication }
            guard (200..<300).contains(put.status) else {
                throw WebDAVError.http(put.status)
            }
            return
        }
        throw WebDAVError.transport("云端持续发生并发修改，请稍后重试")
    }

    private func uploadLocal(_ client: WebDAVClient) async throws {
        let payload = SyncPayload(
            deviceId: LibraryStore.deviceID,
            syncedAt: ISO8601DateFormatter().string(from: Date()),
            playlists: LibraryStore.playlists(),
            playlistTombstones: LibraryStore.playlistTombstones(),
            favorites: LibraryStore.favoriteTracks(),
            favoriteTombstones: LibraryStore.favoriteTombstones()
        )
        let result = try await client.putSyncFile(try encode(payload), etag: nil)
        guard (200..<300).contains(result.status) else {
            throw WebDAVError.http(result.status)
        }
    }

    private func replaceLocalWithRemote(_ client: WebDAVClient) async throws {
        let result = try await client.getSyncFile()
        if result.status == 401 { throw WebDAVError.authentication }
        guard let remote = try parsePayload(result.content) else {
            throw WebDAVError.transport("云端暂无同步数据")
        }
        LibraryStore.saveMergedLibrary(
            playlists: remote.playlists,
            favorites: remote.favorites,
            notify: false
        )
        LibraryStore.savePlaylistTombstones(remote.playlistTombstones)
        LibraryStore.saveFavoriteTombstones(remote.favoriteTombstones)
    }

    private func parsePayload(_ content: String?) throws -> SyncPayload? {
        guard let content, !content.isEmpty else { return nil }
        do {
            let payload = try JSONDecoder().decode(SyncPayload.self, from: Data(content.utf8))
            guard payload.type == "sync" else {
                throw WebDAVError.transport("云端文件不是 BiliMusic 同步数据")
            }
            return payload
        } catch let error as WebDAVError {
            throw error
        } catch {
            throw WebDAVError.transport("云端同步文件解析失败：\(error.localizedDescription)")
        }
    }

    private func encode(_ payload: SyncPayload) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return String(decoding: try encoder.encode(payload), as: UTF8.self)
    }

    private func loadConfig() {
        guard let data = UserDefaults.standard.data(forKey: Self.configKey),
              var decoded = try? JSONDecoder().decode(WebDAVConfig.self, from: data) else {
            return
        }
        // 兼容 1.0.2 早期构建：把 UserDefaults 里的明文密码迁移到 Keychain。
        let legacy = try? JSONDecoder().decode(LegacyWebDAVConfig.self, from: data)
        if let password = legacy?.password, !password.isEmpty {
            if WebDAVCredentialStore.read() == nil {
                WebDAVCredentialStore.save(password)
            }
            if let sanitized = try? JSONEncoder().encode(decoded) {
                UserDefaults.standard.set(sanitized, forKey: Self.configKey)
            }
        }
        decoded.password = WebDAVCredentialStore.read() ?? ""
        config = decoded
    }

    private func installAutoSync() {
        observers.append(NotificationCenter.default.addObserver(
            forName: .biliPlaylistsChanged, object: nil, queue: .main
        ) { [weak self] notification in
            Task { @MainActor in
                guard (notification.object as? SyncController) !== self else { return }
                self?.scheduleAutoSync()
            }
        })
        observers.append(NotificationCenter.default.addObserver(
            forName: .biliFavoritesChanged, object: nil, queue: .main
        ) { [weak self] notification in
            Task { @MainActor in
                guard (notification.object as? SyncController) !== self else { return }
                self?.scheduleAutoSync()
            }
        })
        observers.append(NotificationCenter.default.addObserver(
            forName: .biliSettingsChanged, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.refreshAutoSync() }
        })
        refreshAutoSync()
    }

    private func refreshAutoSync() {
        debounceTask?.cancel()
        periodicTask?.cancel()
        periodicTask = nil
        guard isConfigured, LibraryStore.settings().autoSync else { return }

        periodicTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 15 * 60 * 1_000_000_000)
                guard !Task.isCancelled else { return }
                guard let self, self.isConfigured,
                      LibraryStore.settings().autoSync,
                      !self.isSyncing else { continue }
                _ = await self.sync(.bidirectional)
            }
        }
        scheduleAutoSync()
    }
}

private struct LegacyWebDAVConfig: Decodable {
    var url: String
    var username: String
    var password: String
}
