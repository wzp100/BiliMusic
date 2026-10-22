import XCTest
@testable import BiliMusic

@MainActor
final class SyncIntegrationTests: XCTestCase {
    private var server: MockWebDAVServer!
    private var previousPlaylists: Data?
    private var previousFavorites: Data?
    private var previousPlaylistTombstones: Data?
    private var previousFavoriteTombstones: Data?
    private var previousDownloads: Data?

    override func setUp() async throws {
        try await super.setUp()
        server = try MockWebDAVServer()

        previousPlaylists = UserDefaults.standard.data(forKey: "bilimusic_playlists")
        previousFavorites = UserDefaults.standard.data(forKey: "bilimusic_favorites")
        previousPlaylistTombstones = UserDefaults.standard.data(
            forKey: "bilimusic_playlists_deleted"
        )
        previousFavoriteTombstones = UserDefaults.standard.data(
            forKey: "bilimusic_favorites_deleted"
        )
        previousDownloads = UserDefaults.standard.data(forKey: "bilimusic_downloads_v1")
        LibraryStore.saveMergedLibrary(playlists: [], favorites: [], notify: false)
        LibraryStore.savePlaylistTombstones([])
        LibraryStore.saveFavoriteTombstones([])
    }

    override func tearDown() async throws {
        server.stop()
        restore(previousPlaylists, key: "bilimusic_playlists")
        restore(previousFavorites, key: "bilimusic_favorites")
        restore(previousPlaylistTombstones, key: "bilimusic_playlists_deleted")
        restore(previousFavoriteTombstones, key: "bilimusic_favorites_deleted")
        restore(previousDownloads, key: "bilimusic_downloads_v1")
        try await super.tearDown()
    }

    func testFirstUploadBidirectionalMergeTombstoneAnd412Retry() async throws {
        let client = WebDAVClient(config: WebDAVConfig(
            url: server.baseURL,
            username: "listener",
            password: "secret"
        ))
        let connectionError = await client.testConnection()
        XCTAssertNil(connectionError)

        let localPlaylist = makePlaylist(id: "local", name: "本机歌单", updatedAt: "2026-10-22T10:00:00.000Z")
        LibraryStore.savePlaylists([localPlaylist])
        LibraryStore.saveFavoriteTracks([
            makeTrack(id: "fav-local", likedAt: "2026-10-22T10:00:00.000Z")
        ])

        var result = try await client.getSyncFile()
        XCTAssertEqual(result.status, 404)

        var payload = makePayload(
            playlists: [localPlaylist],
            playlistTombstones: [],
            favorites: [makeTrack(id: "fav-local", likedAt: "2026-10-22T10:00:00.000Z")],
            favoriteTombstones: []
        )
        result = try await client.putSyncFile(encode(payload), etag: result.etag)
        XCTAssertEqual(result.status, 201)
        XCTAssertNotNil(result.etag)

        // 云端新增，同时本地新增，双向合并应保留两边。
        let remotePlaylist = makePlaylist(
            id: "remote",
            name: "云端歌单",
            updatedAt: "2026-10-22T11:00:00.000Z"
        )
        let remoteFavorite = makeTrack(id: "fav-remote", likedAt: "2026-10-22T11:00:00.000Z")
        payload.playlists.append(remotePlaylist)
        payload.favorites.append(remoteFavorite)
        payload.syncedAt = "2026-10-22T11:00:00.000Z"
        result = try await client.putSyncFile(encode(payload), etag: result.etag)
        XCTAssertEqual(result.status, 204)

        let merged = SyncMerge.merge(
            local: LibraryStore.playlists(),
            remote: payload.playlists,
            localTombstones: [],
            remoteTombstones: [],
            id: \.id,
            version: \.updatedAt
        )
        XCTAssertEqual(Set(merged.items.map(\.id)), ["local", "remote"])

        // 删除墓碑必须压过旧版本，避免被云端复活。
        let deleted = Tombstone(id: "local", deletedAt: "2026-10-22T12:00:00.000Z")
        let afterDelete = SyncMerge.merge(
            local: [],
            remote: payload.playlists,
            localTombstones: [deleted],
            remoteTombstones: [],
            id: \.id,
            version: \.updatedAt
        )
        XCTAssertFalse(afterDelete.items.contains { $0.id == "local" })
        XCTAssertTrue(afterDelete.tombstones.isEmpty)

        // 模拟另一个客户端抢先写入，旧的 ETag 必须返回 412。
        result = try await client.getSyncFile()
        XCTAssertEqual(result.status, 200)
        let secondETag = result.etag
        payload.syncedAt = "2026-10-22T12:30:00.000Z"
        result = try await client.putSyncFile(encode(payload), etag: result.etag)
        XCTAssertEqual(result.status, 204)

        let conflict = try await client.putSyncFile(encode(payload), etag: secondETag)
        XCTAssertEqual(conflict.status, 412)
        // 412 之后服务端仍可正常继续响应后续请求。
        result = try await client.getSyncFile()
        XCTAssertEqual(result.status, 200)
    }

    func testCredentialStoreUsesKeychain() throws {
        let marker = "test-\(UUID().uuidString)"
        XCTAssertTrue(WebDAVCredentialStore.save(marker))
        XCTAssertEqual(WebDAVCredentialStore.read(), marker)

        let config = WebDAVConfig(url: "https://example.com/dav", username: "u", password: marker)
        let encoded = String(decoding: try JSONEncoder().encode(config), as: UTF8.self)
        XCTAssertFalse(encoded.contains(marker))
        XCTAssertFalse(encoded.contains("password"))

        WebDAVCredentialStore.delete()
        XCTAssertNil(WebDAVCredentialStore.read())
    }

    func testDownloadLocalPlaybackAndOfflineFallback() async throws {
        let track = try await firstPlayableTrack()
        let downloads = DownloadManager()
        downloads.removeAll()
        downloads.download(track)

        let deadline = Date().addingTimeInterval(90)
        while downloads.isDownloading && Date() < deadline {
            try await Task.sleep(nanoseconds: 200_000_000)
        }
        XCTAssertFalse(downloads.isDownloading, "下载超时")
        XCTAssertTrue(
            downloads.isDownloaded(track),
            "下载失败：\(String(describing: downloads.state(for: track)))"
        )
        guard let offlineURL = downloads.localURL(for: track) else {
            XCTFail("本地路径不存在")
            return
        }
        XCTAssertTrue(FileManager.default.fileExists(atPath: offlineURL.path))
        let item = try XCTUnwrap(downloads.items.first)
        XCTAssertGreaterThan(item.fileSize, 1024)

        // 原在线 URL 故意失效，真实播放器仍必须从本地文件起播。
        var stale = track
        stale.audioUrl = "http://127.0.0.1:1/offline-sentinel.m4s"
        // 新实例从索引恢复，证明 App 重启后离线文件仍可定位。
        let restored = DownloadManager()
        XCTAssertNotNil(restored.localURL(for: stale))

        let player = PlayerController(downloads: downloads)
        player.startForTesting(stale)
        let playbackDeadline = Date().addingTimeInterval(20)
        while player.engine.currentTime < 0.3 && Date() < playbackDeadline {
            try await Task.sleep(nanoseconds: 200_000_000)
        }
        XCTAssertGreaterThan(player.engine.currentTime, 0.3, "本地文件未能起播")
        XCTAssertNil(player.engine.lastError)
        player.engine.stop()

        downloads.remove(track)
        XCTAssertFalse(downloads.isDownloaded(track))
    }

    private func restore(_ data: Data?, key: String) {
        if let data {
            UserDefaults.standard.set(data, forKey: key)
        } else {
            UserDefaults.standard.removeObject(forKey: key)
        }
    }

    private func makePlaylist(id: String, name: String, updatedAt: String) -> Playlist {
        Playlist(
            id: id,
            name: name,
            description: "",
            coverUrl: "",
            tracks: [],
            createdAt: updatedAt,
            updatedAt: updatedAt
        )
    }

    private func makeTrack(id: String, likedAt: String) -> Track {
        Track(
            id: id,
            title: id,
            artist: "测试",
            coverUrl: "",
            duration: 180,
            videoUrl: "",
            bvid: id,
            isLiked: true,
            likedAt: likedAt
        )
    }

    private func makePayload(
        playlists: [Playlist],
        playlistTombstones: [Tombstone],
        favorites: [Track],
        favoriteTombstones: [Tombstone]
    ) -> SyncPayload {
        SyncPayload(
            deviceId: "test-device",
            syncedAt: "2026-10-22T10:00:00.000Z",
            playlists: playlists,
            playlistTombstones: playlistTombstones,
            favorites: favorites,
            favoriteTombstones: favoriteTombstones
        )
    }

    private func encode(_ payload: SyncPayload) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return String(decoding: try encoder.encode(payload), as: UTF8.self)
    }

    private func firstPlayableTrack() async throws -> Track {
        let songs = try await BiliMusicAPI.comprehensiveRank(pageSize: 10)
        for song in songs {
            if (try? await BiliPlayAPI.extractAudio(
                bvid: song.bvid,
                aid: song.aid,
                cid: song.cid,
                quality: .high
            )) != nil {
                return song.track
            }
        }
        throw BiliError.unsupported("排行榜中没有可下载曲目")
    }
}

/// 最小 WebDAV 服务，覆盖 Basic Auth、MKCOL、GET/PUT、ETag 与 412。
private final class MockWebDAVServer: @unchecked Sendable {
    let baseURL: String
    private(set) var requestLog: [String] = []

    private let listenerFD: Int32
    private let port: UInt16
    private let queue = DispatchQueue(
        label: "bilimusic.mock-webdav",
        qos: .userInitiated,
        attributes: .concurrent
    )
    private var content: String?
    private var etag: String?
    private var running = true

    init() throws {
        let socketFD = socket(AF_INET, SOCK_STREAM, 0)
        guard socketFD >= 0 else { throw POSIXError(.EIO) }

        var reuse: Int32 = 1
        setsockopt(socketFD, SOL_SOCKET, SO_REUSEADDR, &reuse, socklen_t(MemoryLayout<Int32>.size))

        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = 0
        address.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))

        let bindResult = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(socketFD, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bindResult == 0, listen(socketFD, 16) == 0 else {
            close(socketFD)
            throw POSIXError(.EADDRINUSE)
        }

        var bound = sockaddr_in()
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        _ = withUnsafeMutablePointer(to: &bound) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                getsockname(socketFD, $0, &length)
            }
        }
        port = UInt16(bigEndian: bound.sin_port)
        baseURL = "http://127.0.0.1:\(port)/dav"
        listenerFD = socketFD

        queue.async { [weak self] in self?.acceptLoop() }
    }

    deinit {
        stop()
    }

    func stop() {
        running = false
        shutdown(listenerFD, SHUT_RDWR)
        close(listenerFD)
    }

    private func acceptLoop() {
        while running {
            let client = accept(listenerFD, nil, nil)
            guard client >= 0 else { return }
            queue.async { [weak self] in
                self?.handle(client)
                close(client)
            }
        }
    }

    private func handle(_ client: Int32) {
        guard let request = readRequest(client) else { return }
        let path = request.path.split(separator: "?", maxSplits: 1).first.map(String.init) ?? request.path
        requestLog.append("\(request.method) \(path)")

        guard request.headers["authorization"] == basicAuthorization else {
            respond(client, status: 401, reason: "Unauthorized")
            return
        }

        switch (request.method, path) {
        case ("PROPFIND", "/dav"), ("PROPFIND", "/dav/"):
            respond(client, status: 207, reason: "Multi-Status")
        case ("MKCOL", "/dav/bilimusic"), ("MKCOL", "/dav/bilimusic/"):
            respond(client, status: 201, reason: "Created")
        case ("GET", "/dav/bilimusic/sync.json"):
            guard let content else {
                respond(client, status: 404, reason: "Not Found")
                return
            }
            respond(
                client,
                status: 200,
                reason: "OK",
                headers: etag.map { ["ETag": $0] } ?? [:],
                body: Data(content.utf8)
            )
        case ("PUT", "/dav/bilimusic/sync.json"):
            if let current = etag,
               let expected = request.headers["if-match"],
               expected != current {
                respond(client, status: 412, reason: "Precondition Failed")
                return
            }
            let existed = content != nil
            content = String(decoding: request.body, as: UTF8.self)
            etag = "\"\(UUID().uuidString)\""
            respond(
                client,
                status: existed ? 204 : 201,
                reason: existed ? "No Content" : "Created",
                headers: ["ETag": etag!]
            )
        default:
            respond(client, status: 404, reason: "Not Found")
        }
    }

    private var basicAuthorization: String {
        "Basic \(Data("listener:secret".utf8).base64EncodedString())"
    }

    private func readRequest(_ client: Int32) -> (method: String, path: String, headers: [String: String], body: Data)? {
        var data = Data()
        var buffer = [UInt8](repeating: 0, count: 4096)
        while !data.contains(Data("\r\n\r\n".utf8)) {
            let count = recv(client, &buffer, buffer.count, 0)
            guard count > 0 else { return nil }
            data.append(buffer, count: count)
        }
        guard let separator = data.range(of: Data("\r\n\r\n".utf8)) else { return nil }
        let headerData = data[..<separator.lowerBound]
        var body = Data(data[separator.upperBound...])
        let lines = String(decoding: headerData, as: UTF8.self).components(separatedBy: "\r\n")
        let first = lines.first?.split(separator: " ") ?? []
        guard first.count >= 2 else { return nil }

        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let key = line[..<colon].lowercased()
            let value = line[line.index(after: colon)...]
                .trimmingCharacters(in: .whitespaces)
            headers[key] = value
        }
        let length = Int(headers["content-length"] ?? "0") ?? 0
        while body.count < length {
            let count = recv(client, &buffer, min(buffer.count, length - body.count), 0)
            guard count > 0 else { break }
            body.append(buffer, count: count)
        }
        return (String(first[0]), String(first[1]), headers, body)
    }

    private func respond(
        _ client: Int32,
        status: Int,
        reason: String,
        headers: [String: String] = [:],
        body: Data = Data()
    ) {
        var text = "HTTP/1.1 \(status) \(reason)\r\n"
        text += "Content-Length: \(body.count)\r\nConnection: close\r\n"
        for (key, value) in headers {
            text += "\(key): \(value)\r\n"
        }
        text += "\r\n"
        var data = Data(text.utf8)
        data.append(body)
        data.withUnsafeBytes { bytes in
            guard let base = bytes.baseAddress else { return }
            _ = send(client, base, data.count, 0)
        }
    }
}
