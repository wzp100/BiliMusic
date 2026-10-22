import Foundation

/// 本地资料库：最近播放、喜欢、歌单、设置与墓碑。
///
/// 与 Electron 端 `src/utils/storage.ts` 语义一致：删除会留墓碑，
/// 供云同步区分「本端删除」与「本端从未有过」。
enum LibraryStore {
    private static let recentKey = "bilimusic_recent"
    private static let favoritesKey = "bilimusic_favorites"
    private static let playlistsKey = "bilimusic_playlists"
    private static let playlistTombstonesKey = "bilimusic_playlists_deleted"
    private static let favoriteTombstonesKey = "bilimusic_favorites_deleted"
    private static let settingsKey = "bilimusic_settings"
    private static let deviceKey = "bilimusic_device_id"
    private static let lastSyncKey = "bilimusic_last_sync"

    private static let encoder = JSONEncoder()
    private static let decoder = JSONDecoder()

    private static func read<T: Decodable>(_ key: String, as type: T.Type) -> T? {
        guard let data = UserDefaults.standard.data(forKey: key) else { return nil }
        return try? decoder.decode(type, from: data)
    }

    private static func write<T: Encodable>(_ key: String, _ value: T) {
        guard let data = try? encoder.encode(value) else { return }
        UserDefaults.standard.set(data, forKey: key)
    }

    // MARK: - 最近播放

    static func recentTracks() -> [Track] {
        read(recentKey, as: [Track].self) ?? []
    }

    static func saveRecentTracks(_ tracks: [Track]) {
        write(recentKey, Array(tracks.prefix(50)))
    }

    static func addRecentTrack(_ track: Track) {
        var recent = recentTracks().filter { $0.id != track.id }
        recent.insert(track, at: 0)
        saveRecentTracks(recent)
    }

    // MARK: - 喜欢

    static func favoriteTracks() -> [Track] {
        read(favoritesKey, as: [Track].self) ?? []
    }

    static func saveFavoriteTracks(_ tracks: [Track]) {
        write(favoritesKey, tracks)
        NotificationCenter.default.post(name: .biliFavoritesChanged, object: nil)
    }

    /// 供 WebDAV 合并批量落盘，避免同步过程重复广播中间状态。
    static func saveMergedLibrary(
        playlists: [Playlist],
        favorites: [Track],
        notify: Bool = true
    ) {
        write(playlistsKey, playlists)
        write(favoritesKey, favorites)
        guard notify else { return }
        NotificationCenter.default.post(name: .biliPlaylistsChanged, object: nil)
        NotificationCenter.default.post(name: .biliFavoritesChanged, object: nil)
    }

    @discardableResult
    static func toggleFavorite(_ track: Track) -> [Track] {
        var favorites = favoriteTracks()
        if let index = favorites.firstIndex(where: { $0.id == track.id }) {
            favorites.remove(at: index)
            addTombstone(favoriteTombstonesKey, id: track.id)
        } else {
            var liked = track
            liked.isLiked = true
            liked.likedAt = ISO8601DateFormatter().string(from: Date())
            favorites.insert(liked, at: 0)
            removeTombstone(favoriteTombstonesKey, id: track.id)
        }
        saveFavoriteTracks(favorites)
        return favorites
    }

    @discardableResult
    static func removeFavorite(id: String) -> [Track] {
        let favorites = favoriteTracks().filter { $0.id != id }
        addTombstone(favoriteTombstonesKey, id: id)
        saveFavoriteTracks(favorites)
        return favorites
    }

    static func isFavorite(id: String) -> Bool {
        favoriteTracks().contains { $0.id == id }
    }

    // MARK: - 歌单

    static func playlists() -> [Playlist] {
        read(playlistsKey, as: [Playlist].self) ?? []
    }

    static func savePlaylists(_ playlists: [Playlist]) {
        write(playlistsKey, playlists)
        NotificationCenter.default.post(name: .biliPlaylistsChanged, object: nil)
    }

    @discardableResult
    static func createPlaylist(name: String, description: String = "", coverUrl: String = "") -> Playlist {
        let now = ISO8601DateFormatter().string(from: Date())
        let playlist = Playlist(
            id: UUID().uuidString,
            name: name.trimmingCharacters(in: .whitespaces),
            description: description.trimmingCharacters(in: .whitespaces),
            coverUrl: coverUrl.trimmingCharacters(in: .whitespaces),
            tracks: [],
            createdAt: now,
            updatedAt: now
        )
        savePlaylists([playlist] + playlists())
        return playlist
    }

    static func playlist(id: String) -> Playlist? {
        playlists().first { $0.id == id }
    }

    static func updatePlaylist(_ playlist: Playlist) {
        var updated = playlist
        updated.updatedAt = ISO8601DateFormatter().string(from: Date())
        savePlaylists(playlists().map { $0.id == playlist.id ? updated : $0 })
    }

    static func deletePlaylist(id: String) {
        addTombstone(playlistTombstonesKey, id: id)
        savePlaylists(playlists().filter { $0.id != id })
    }

    @discardableResult
    static func addTrack(_ track: Track, toPlaylist playlistID: String) -> Playlist? {
        addTracks([track], toPlaylist: playlistID)
    }

    /// 同一 bvid 视为重复，避免多 P 曲目把同一稿件灌满歌单。
    @discardableResult
    static func addTracks(_ tracks: [Track], toPlaylist playlistID: String) -> Playlist? {
        guard !tracks.isEmpty else { return playlist(id: playlistID) }
        var updated: Playlist?
        let all = playlists().map { playlist -> Playlist in
            guard playlist.id == playlistID else { return playlist }
            var existingIDs = Set(playlist.tracks.map(\.id))
            var existingBvids = Set(playlist.tracks.map(\.bvid).filter { !$0.isEmpty })
            var next = playlist.tracks
            for track in tracks {
                if existingIDs.contains(track.id) { continue }
                if !track.bvid.isEmpty, existingBvids.contains(track.bvid) { continue }
                next.append(track)
                existingIDs.insert(track.id)
                if !track.bvid.isEmpty { existingBvids.insert(track.bvid) }
            }
            var result = playlist
            result.tracks = next
            result.coverUrl = playlist.coverUrl.isEmpty
                ? (next.first?.coverUrl ?? "")
                : playlist.coverUrl
            result.updatedAt = ISO8601DateFormatter().string(from: Date())
            updated = result
            return result
        }
        if updated != nil { savePlaylists(all) }
        return updated
    }

    @discardableResult
    static func removeTracks(_ trackIDs: [String], fromPlaylist playlistID: String) -> Playlist? {
        let ids = Set(trackIDs)
        guard !ids.isEmpty else { return playlist(id: playlistID) }
        var updated: Playlist?
        let all = playlists().map { playlist -> Playlist in
            guard playlist.id == playlistID else { return playlist }
            var result = playlist
            result.tracks = playlist.tracks.filter { !ids.contains($0.id) }
            result.updatedAt = ISO8601DateFormatter().string(from: Date())
            updated = result
            return result
        }
        if updated != nil { savePlaylists(all) }
        return updated
    }

    // MARK: - 导入 / 导出

    struct PlaylistExport: Codable {
        var app: String = "biliMusic"
        var type: String = "playlists"
        var version: Int = 1
        var exportedAt: String
        var playlists: [Playlist]
    }

    static func exportPlaylists() -> PlaylistExport {
        PlaylistExport(exportedAt: ISO8601DateFormatter().string(from: Date()), playlists: playlists())
    }

    /// 导入歌单：重名追加「导入」后缀，id 冲突则重新生成。
    @discardableResult
    static func importPlaylists(from data: Data) throws -> (imported: Int, skipped: Int) {
        let decoder = JSONDecoder()
        var incoming: [Playlist] = []
        if let direct = try? decoder.decode([Playlist].self, from: data) {
            incoming = direct
        } else if let wrapper = try? decoder.decode(PlaylistExport.self, from: data) {
            incoming = wrapper.playlists
        } else {
            throw BiliError.decode("文件中没有找到歌单列表")
        }

        let now = ISO8601DateFormatter().string(from: Date())
        let existing = playlists()
        var existingIDs = Set(existing.map(\.id))
        var existingNames = Set(existing.map { $0.name.trimmingCharacters(in: .whitespaces) })

        var imported: [Playlist] = []
        var skipped = 0
        for item in incoming {
            let name = item.name.trimmingCharacters(in: .whitespaces)
            guard !name.isEmpty else { skipped += 1; continue }

            var playlist = item
            if existingIDs.contains(playlist.id) { playlist.id = UUID().uuidString }
            existingIDs.insert(playlist.id)

            if existingNames.contains(name) { playlist.name = "\(name) 导入" }
            existingNames.insert(playlist.name)
            playlist.createdAt = playlist.createdAt.isEmpty ? now : playlist.createdAt
            playlist.updatedAt = now
            if playlist.coverUrl.isEmpty {
                playlist.coverUrl = playlist.tracks.first?.coverUrl ?? ""
            }
            imported.append(playlist)
        }

        if !imported.isEmpty { savePlaylists(imported + existing) }
        return (imported.count, skipped)
    }

    // MARK: - 设置

    static func settings() -> AppSettings {
        read(settingsKey, as: AppSettings.self) ?? AppSettings()
    }

    static func saveSettings(_ settings: AppSettings) {
        write(settingsKey, settings)
        NotificationCenter.default.post(name: .biliSettingsChanged, object: nil)
    }

    static func updateSettings(_ patch: (inout AppSettings) -> Void) {
        var settings = settings()
        patch(&settings)
        saveSettings(settings)
    }

    // MARK: - 同步元数据

    static var deviceID: String {
        if let existing = UserDefaults.standard.string(forKey: deviceKey) { return existing }
        let id = UUID().uuidString
        UserDefaults.standard.set(id, forKey: deviceKey)
        return id
    }

    static var lastSync: String {
        get { UserDefaults.standard.string(forKey: lastSyncKey) ?? "" }
        set { UserDefaults.standard.set(newValue, forKey: lastSyncKey) }
    }

    // MARK: - 墓碑

    static func playlistTombstones() -> [Tombstone] {
        read(playlistTombstonesKey, as: [Tombstone].self) ?? []
    }

    static func savePlaylistTombstones(_ list: [Tombstone]) {
        write(playlistTombstonesKey, list)
    }

    static func favoriteTombstones() -> [Tombstone] {
        read(favoriteTombstonesKey, as: [Tombstone].self) ?? []
    }

    static func saveFavoriteTombstones(_ list: [Tombstone]) {
        write(favoriteTombstonesKey, list)
    }

    private static func addTombstone(_ key: String, id: String) {
        var list: [Tombstone] = read(key, as: [Tombstone].self) ?? []
        list.removeAll { $0.id == id }
        list.append(Tombstone(id: id, deletedAt: ISO8601DateFormatter().string(from: Date())))
        write(key, list)
    }

    private static func removeTombstone(_ key: String, id: String) {
        let list: [Tombstone] = read(key, as: [Tombstone].self) ?? []
        write(key, list.filter { $0.id != id })
    }
}

// MARK: - 双向合并

/// 云同步合并逻辑：按 id 取版本较新者，墓碑晚于版本则删除胜出。
/// ISO 8601 字符串可直接按字典序比较时间先后。
enum SyncMerge {
    static func mergeTombstones(_ lhs: [Tombstone], _ rhs: [Tombstone]) -> [Tombstone] {
        var latest: [String: String] = [:]
        for tombstone in lhs + rhs {
            if let existing = latest[tombstone.id], existing >= tombstone.deletedAt { continue }
            latest[tombstone.id] = tombstone.deletedAt
        }
        return latest.map { Tombstone(id: $0.key, deletedAt: $0.value) }
    }

    static func merge<T>(
        local: [T],
        remote: [T],
        localTombstones: [Tombstone],
        remoteTombstones: [Tombstone],
        id: (T) -> String,
        version: (T) -> String
    ) -> (items: [T], tombstones: [Tombstone]) {
        let tombstones = mergeTombstones(localTombstones, remoteTombstones)
        let tombstoneByID = Dictionary(tombstones.map { ($0.id, $0.deletedAt) }, uniquingKeysWith: max)

        var byID: [String: T] = [:]
        for item in local + remote {
            let key = id(item)
            if let existing = byID[key], version(existing) >= version(item) { continue }
            byID[key] = item
        }

        var items: [T] = []
        var surviving = Set<String>()
        var consumedTombstones = Set<String>()
        for item in byID.values {
            let key = id(item)
            if let deletedAt = tombstoneByID[key], deletedAt >= version(item) {
                consumedTombstones.insert(key)
                continue
            }
            items.append(item)
            surviving.insert(key)
        }
        // 墓碑完成一次合并使命后即可剪除；否则过期墓碑会永远留在同步文件中。
        return (
            items,
            tombstones.filter {
                !surviving.contains($0.id) && !consumedTombstones.contains($0.id)
            }
        )
    }
}
