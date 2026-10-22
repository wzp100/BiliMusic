import Foundation

/// B站图片地址统一转 https：http:// 的 hdslb 图在部分环境下会加载失败。
func normalizeBiliImageUrl(_ url: String) -> String {
    guard !url.isEmpty else { return "" }
    if url.hasPrefix("https://") { return url }
    if url.hasPrefix("http://") { return "https://" + url.dropFirst("http://".count) }
    if url.hasPrefix("//") { return "https:" + url }
    return "https:" + url
}

private func dict(_ value: Any?) -> [String: Any] {
    value as? [String: Any] ?? [:]
}

private func array(_ value: Any?) -> [[String: Any]] {
    value as? [[String: Any]] ?? []
}

func resolveDurationMilliseconds(since start: ContinuousClock.Instant) -> Int {
    let duration = ContinuousClock.now - start
    let seconds = Double(duration.components.seconds)
    let attoseconds = Double(duration.components.attoseconds)
    return Int((seconds + attoseconds / 1_000_000_000_000_000_000) * 1000)
}

private func int(_ value: Any?) -> Int {
    switch value {
    case let v as Int: return v
    case let v as Double: return Int(v)
    case let v as String: return Int(v) ?? 0
    case let v as NSNumber: return v.intValue
    default: return 0
    }
}

private func string(_ value: Any?) -> String {
    switch value {
    case let v as String: return v
    case let v as Int: return String(v)
    case let v as Double: return String(Int(v))
    default: return ""
    }
}

/// 时长可能是 `12:34`、`1:02:33` 或秒数。
func parseDuration(_ value: Any?) -> TimeInterval {
    if let text = value as? String, text.contains(":") {
        let parts = text.split(separator: ":").compactMap { Double($0) }
        switch parts.count {
        case 2: return parts[0] * 60 + parts[1]
        case 3: return parts[0] * 3600 + parts[1] * 60 + parts[2]
        default: return 0
        }
    }
    return TimeInterval(int(value))
}

private func stripHTML(_ value: String) -> String {
    value.replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
        .replacingOccurrences(of: "&amp;", with: "&")
        .replacingOccurrences(of: "&quot;", with: "\"")
        .replacingOccurrences(of: "&#39;", with: "'")
        .replacingOccurrences(of: "&lt;", with: "<")
        .replacingOccurrences(of: "&gt;", with: ">")
}

// MARK: - 用户

enum BiliUserAPI {
    static func nav() async throws -> UserInfo {
        let data = try await BiliSession.shared.send("/x/web-interface/nav") as? [String: Any] ?? [:]
        var user = UserInfo()
        user.isLogin = (data["isLogin"] as? Bool) ?? false
        user.mid = int(data["mid"])
        user.uname = string(data["uname"])
        user.face = normalizeBiliImageUrl(string(data["face"]))
        user.vipType = int(data["vipType"])
        user.vipStatus = int(dict(data["vipStatus"]))
        return user
    }
}

// MARK: - 搜索

enum BiliSearchAPI {
    static func searchVideo(keyword: String, page: Int = 1, pageSize: Int = 20) async throws
        -> (items: [SearchItem], totalPages: Int, totalResults: Int) {
        let data = dict(try await BiliSession.shared.sendSigned(
            "/x/web-interface/wbi/search/type",
            params: [
                "search_type": "video",
                "keyword": keyword,
                "page": String(page),
                "page_size": String(pageSize),
            ]
        ))

        let items = array(data["result"]).compactMap { row -> SearchItem? in
            let bvid = string(row["bvid"])
            guard !bvid.isEmpty else { return nil }
            return SearchItem(
                bvid: bvid,
                aid: int(row["aid"]),
                title: stripHTML(string(row["title"])),
                author: string(row["author"]),
                play: int(row["play"]),
                duration: parseDuration(row["duration"]),
                pic: normalizeBiliImageUrl(string(row["pic"]))
            )
        }
        let totalResults = int(data["numResults"])
        let totalPages = int(data["numPages"]).nonZero ?? max(1, Int(ceil(Double(totalResults) / Double(pageSize))))
        return (items, totalPages, totalResults)
    }

    static func searchUser(keyword: String, page: Int = 1, pageSize: Int = 20) async throws
        -> (items: [UpUser], totalPages: Int, totalResults: Int) {
        let data = dict(try await BiliSession.shared.sendSigned(
            "/x/web-interface/wbi/search/type",
            params: [
                "search_type": "bili_user",
                "keyword": keyword,
                "page": String(page),
                "page_size": String(pageSize),
            ]
        ))
        let items = array(data["result"]).compactMap { row -> UpUser? in
            let mid = int(row["mid"])
            guard mid > 0 else { return nil }
            return UpUser(
                mid: mid,
                name: string(row["uname"]),
                sign: string(row["usign"]),
                fans: int(row["fans"]),
                videos: int(row["videos"]),
                avatar: normalizeBiliImageUrl(string(row["upic"]))
            )
        }
        let totalResults = int(data["numResults"])
        return (items, int(data["numPages"]).nonZero ?? 1, totalResults)
    }

    /// UP 主投稿列表。该接口有 -352 风控，需要完整浏览器指纹与 Cookie。
    static func userVideos(mid: Int, page: Int = 1, pageSize: Int = 30, order: String = "pubdate") async throws
        -> (items: [SearchItem], total: Int) {
        let data = dict(try await BiliSession.shared.sendSigned(
            "/x/space/wbi/arc/search",
            params: [
                "mid": String(mid),
                "pn": String(page),
                "ps": String(pageSize),
                "order": order,
                "platform": "web",
            ],
            referer: "https://space.bilibili.com/\(mid)/video"
        ))
        let list = dict(data["list"])
        let items = array(list["vlist"]).compactMap { row -> SearchItem? in
            let bvid = string(row["bvid"])
            guard !bvid.isEmpty else { return nil }
            return SearchItem(
                bvid: bvid,
                aid: int(row["aid"]),
                title: stripHTML(string(row["title"])),
                author: string(row["author"]),
                play: int(row["play"]),
                duration: parseDuration(row["length"]),
                pic: normalizeBiliImageUrl(string(row["pic"]))
            )
        }
        return (items, int(dict(data["page"])["count"]))
    }
}

// MARK: - 视频

struct VideoPage: Hashable, Sendable {
    var cid: Int
    var page: Int
    var part: String
    var duration: TimeInterval
}

struct VideoDetail: Hashable, Sendable {
    var bvid: String
    var aid: Int
    var title: String
    var desc: String
    var pic: String
    var ownerName: String
    var ownerMid: Int
    var duration: TimeInterval
    var cid: Int
    var videos: Int
    var pages: [VideoPage]
    var view: Int
}

enum BiliVideoAPI {
    static func detail(bvid: String) async throws -> VideoDetail {
        let data = dict(try await BiliSession.shared.send("/x/web-interface/view", params: ["bvid": bvid]))
        let owner = dict(data["owner"])
        let stat = dict(data["stat"])
        return VideoDetail(
            bvid: string(data["bvid"]),
            aid: int(data["aid"]),
            title: string(data["title"]),
            desc: string(data["desc"]),
            pic: normalizeBiliImageUrl(string(data["pic"])),
            ownerName: string(owner["name"]),
            ownerMid: int(owner["mid"]),
            duration: parseDuration(data["duration"]),
            cid: int(data["cid"]),
            videos: int(data["videos"]),
            pages: array(data["pages"]).enumerated().map { index, row in
                VideoPage(
                    cid: int(row["cid"]),
                    page: int(row["page"]).nonZero ?? (index + 1),
                    part: string(row["part"]),
                    duration: parseDuration(row["duration"])
                )
            },
            view: int(stat["view"])
        )
    }
}

// MARK: - 音频流

struct AudioStream: Hashable, Sendable {
    var id: Int
    var bandwidth: Int
    var mimeType: String
    var baseUrl: String
}

struct TrackSource: Hashable, Sendable {
    var bvid: String
    var aid: Int
    var cid: Int
    var title: String
    var artist: String
    var coverUrl: String
    var duration: TimeInterval
    var audioUrl: String
    var audioQuality: Int
    var audioMimeType: String
}
extension TrackSource: Codable {}

/// 起播只需要 BV/aid + cid。详情接口只用于展示，网络慢时不应阻塞播放。
private struct PlayableIdentity: Sendable {
    var bvid: String
    var aid: Int
    var cid: Int
}

enum BiliPlayAPI {
    /// `fnval=16` 请求 DASH 格式以拿到独立音频流。
    static func playUrl(bvid: String?, aid: Int?, cid: Int) async throws -> [AudioStream] {
        var params: [String: String] = [
            "cid": String(cid),
            "qn": "0",
            "fnver": "0",
            "fnval": "16",
            "fourk": "1",
        ]
        if let bvid, !bvid.isEmpty {
            params["bvid"] = bvid
        } else if let aid, aid > 0 {
            params["avid"] = String(aid)
        }
        let data = dict(try await BiliSession.shared.send("/x/player/playurl", params: params))
        let dash = dict(data["dash"])
        return array(dash["audio"]).map { row in
            AudioStream(
                id: int(row["id"]),
                bandwidth: int(row["bandwidth"]),
                mimeType: string(row["mimeType"]),
                baseUrl: string(row["baseUrl"])
            )
        }
    }

    /// 已解析音源的短缓存。播放 URL 会过期，因此只保留 45 分钟；
    /// 点击列表中最近播过的同一首可直接复用，省去两段接口请求。
    static func cachedExtractAudio(
        bvid: String,
        aid: String? = nil,
        cid: String? = nil,
        quality: AudioQuality = LibraryStore.settings().playQuality,
        cacheKey: String
    ) async throws -> TrackSource {
        if let cached = await TrackSourceCache.shared.get(cacheKey) {
            await PlaybackLatencyRecorder.shared.noteCacheHit()
            return cached
        }
        let resolveStart = ContinuousClock.now
        let source = try await extractAudio(
            bvid: bvid,
            aid: aid,
            cid: cid,
            quality: quality
        )
        await TrackSourceCache.shared.put(source, forKey: cacheKey)
        await PlaybackLatencyRecorder.shared.noteResolve(
            milliseconds: resolveDurationMilliseconds(since: resolveStart)
        )
        return source
    }

    /// 按设置选择音质。DASH 流缺失时会退回当前最高可用档位。
    static func bestAudio(_ streams: [AudioStream], quality: AudioQuality = .high) -> AudioStream? {
        let targetBandwidth: Int?
        switch quality {
        case .standard: targetBandwidth = 64_000
        case .high: targetBandwidth = 192_000
        case .lossless: targetBandwidth = nil
        }
        if let targetBandwidth,
           let match = streams.min(by: {
               abs($0.bandwidth - targetBandwidth) < abs($1.bandwidth - targetBandwidth)
           }) {
            return match
        }
        return streams.max { $0.bandwidth < $1.bandwidth }
    }

    /// 一键从 BV 号解析可播放音源。
    ///
    /// fallback 用于音乐中心曲目：部分曲目的 bvid 稿件已不存在
    /// （`/x/web-interface/view` 返回 -404），但其音乐原生流可经 avid+cid 直取。
    static func extractAudio(
        bvid: String,
        aid: String? = nil,
        cid: String? = nil,
        quality: AudioQuality = LibraryStore.settings().playQuality
    ) async throws -> TrackSource {
        do {
            let identity = try await playableIdentity(
                bvid: bvid,
                aid: aid,
                cid: cid
            )
            var source = try await source(for: identity, quality: quality)
            let detail = try? await BiliVideoAPI.detail(bvid: identity.bvid)
            if let detail {
                source.title = detail.title
                source.artist = detail.ownerName
                source.coverUrl = detail.pic
                if source.duration == 0 { source.duration = detail.duration }
            }
            return source
        } catch {
            guard let aid, let cid, let aidValue = Int(aid).flatMap({ $0 == 0 ? nil : $0 }), let cidValue = Int(cid).flatMap({ $0 == 0 ? nil : $0 }) else {
                throw error
            }
            return try await extractAudioByAvidCid(
                aid: aidValue,
                cid: cidValue,
                bvid: bvid,
                quality: quality
            )
        }
    }

    private static func playableIdentity(
        bvid: String,
        aid: String?,
        cid: String?
    ) async throws -> PlayableIdentity {
        if let aid = aid.flatMap(Int.init).flatMap({ $0 == 0 ? nil : $0 }),
           let cid = cid.flatMap(Int.init).flatMap({ $0 == 0 ? nil : $0 }) {
            return PlayableIdentity(bvid: bvid, aid: aid, cid: cid)
        }
        let detail = try await BiliVideoAPI.detail(bvid: bvid)
        return PlayableIdentity(bvid: detail.bvid, aid: detail.aid, cid: detail.cid)
    }

    private static func source(
        for identity: PlayableIdentity,
        quality: AudioQuality
    ) async throws -> TrackSource {
        var streams: [AudioStream]
        do {
            streams = try await playUrl(bvid: identity.bvid, aid: nil, cid: identity.cid)
        } catch {
            // 多 P 或音乐中心曲目：退回 avid 直取。
            streams = try await playUrl(bvid: nil, aid: identity.aid, cid: identity.cid)
        }
        guard let best = bestAudio(streams, quality: quality) else {
            throw BiliError.unsupported("没有可用的音频流")
        }
        return TrackSource(
            bvid: identity.bvid,
            aid: identity.aid,
            cid: identity.cid,
            title: "",
            artist: "",
            coverUrl: "",
            duration: 0,
            audioUrl: best.baseUrl,
            audioQuality: best.id,
            audioMimeType: best.mimeType
        )
    }

    /// 不经 view 接口直取音频流；封面与标题由调用方保留。
    static func extractAudioByAvidCid(
        aid: Int,
        cid: Int,
        bvid: String = "",
        quality: AudioQuality = LibraryStore.settings().playQuality
    ) async throws -> TrackSource {
        let streams = try await playUrl(bvid: nil, aid: aid, cid: cid)
        guard let best = bestAudio(streams, quality: quality) else {
            throw BiliError.unsupported("没有可用的音频流")
        }
        return TrackSource(
            bvid: bvid,
            aid: aid,
            cid: cid,
            title: "",
            artist: "",
            coverUrl: "",
            duration: 0,
            audioUrl: best.baseUrl,
            audioQuality: best.id,
            audioMimeType: best.mimeType
        )
    }

    /// 多 P 视频展开为专辑队列：单集标题优先，视频总标题作为专辑名。
    static func pageTracks(for track: Track) async throws -> [Track] {
        let bvid = track.bvid.isEmpty ? track.id : track.bvid
        guard !bvid.isEmpty else { return [track] }
        let detail = try await BiliVideoAPI.detail(bvid: bvid)
        guard detail.pages.count > 1 else { return [track] }

        return detail.pages.map { page in
            var item = track
            item.id = "\(bvid)-p\(page.page)"
            item.title = page.part.isEmpty ? detail.title : page.part
            item.albumTitle = detail.title
            item.artist = detail.ownerName
            item.coverUrl = detail.pic
            item.duration = page.duration
            item.videoUrl = "https://www.bilibili.com/video/\(bvid)?p=\(page.page)"
            item.bvid = bvid
            item.aid = String(detail.aid)
            item.cid = String(page.cid)
            item.audioUrl = nil
            return item
        }
    }
}

actor TrackSourceCache {
    static let shared = TrackSourceCache()
    private static let key = "bilimusic_track_source_cache"
    private static let ttl: TimeInterval = 45 * 60
    private var cache: [String: CachedSource]?

    private struct CacheFile: Codable {
        var items: [String: CachedSource]
    }

    struct CachedSource: Codable {
        var source: TrackSource
        var savedAt: Date
    }

    func get(_ id: String) -> TrackSource? {
        if cache == nil { load() }
        guard let item = cache?[id],
              Date().timeIntervalSince(item.savedAt) < Self.ttl,
              URL(string: item.source.audioUrl) != nil
        else {
            if cache?.removeValue(forKey: id) != nil { save() }
            return nil
        }
        return item.source
    }

    func put(_ source: TrackSource, forKey id: String) {
        if cache == nil { load() }
        cache?[id] = CachedSource(source: source, savedAt: Date())
        save()
    }

    private func load() {
        guard let data = UserDefaults.standard.data(forKey: Self.key),
              let file = try? JSONDecoder().decode(CacheFile.self, from: data) else {
            cache = [:]
            return
        }
        cache = file.items
    }

    private func save() {
        guard let cache else { return }
        let expired = Date().addingTimeInterval(-Self.ttl)
        let items = cache.filter { $0.value.savedAt > expired }
        guard let data = try? JSONEncoder().encode(CacheFile(items: items)) else { return }
        UserDefaults.standard.set(data, forKey: Self.key)
    }
}

// MARK: - 发现 / 排行

struct VideoInfo: Identifiable, Hashable, Sendable {
    var id: String { bvid }
    var bvid: String
    var aid: Int
    var cid: Int
    var title: String
    var desc: String
    var pic: String
    var ownerName: String
    var ownerMid: Int
    var duration: TimeInterval
    var view: Int
    var like: Int
    var favorite: Int
    var audioUrl: String?

    var track: Track {
        Track(
            id: bvid,
            title: title,
            artist: ownerName,
            coverUrl: pic,
            duration: duration,
            videoUrl: "https://www.bilibili.com/video/\(bvid)",
            bvid: bvid,
            audioUrl: audioUrl,
            aid: String(aid),
            cid: cid > 0 ? String(cid) : nil,
            playCount: view
        )
    }
}

enum BiliDiscoverAPI {
    private static func parse(_ row: [String: Any]) -> VideoInfo {
        let stat = dict(row["stat"])
        let owner = dict(row["owner"])
        return VideoInfo(
            bvid: string(row["bvid"]),
            aid: int(row["aid"]),
            cid: int(row["cid"]),
            title: string(row["title"]),
            desc: string(row["description"]).isEmpty ? string(row["desc"]) : string(row["description"]),
            pic: normalizeBiliImageUrl(string(row["pic"]).isEmpty ? string(row["cover"]) : string(row["pic"])),
            ownerName: string(row["author"]).isEmpty ? string(owner["name"]) : string(row["author"]),
            ownerMid: int(row["mid"]).nonZero ?? int(owner["mid"]),
            duration: parseDuration(row["duration"]),
            view: int(row["play"]).nonZero ?? int(stat["view"]),
            like: int(stat["like"]),
            favorite: int(row["favorites"]).nonZero ?? int(stat["favorite"])
        )
    }

    /// 音乐区排行榜。该页面由 `/x/web-interface/ranking/v2?rid=1003` 注水。
    static func musicRanking() async throws -> [VideoInfo] {
        let data = dict(try await BiliSession.shared.send(
            "/x/web-interface/ranking/v2",
            params: [
                "rid": "1003",
                "type": "all",
                "web_location": "333.934",
                "_": String(Int(Date().timeIntervalSince1970 * 1000)),
            ],
            referer: BiliEndpoints.musicRankPage
        ))
        return array(data["list"]).map(parse)
    }

    /// 音乐频道推荐。动态分区接口已下线，失败时退回个性化推荐。
    static func musicChannel(page: Int = 1, pageSize: Int = 20) async throws -> [VideoInfo] {
        do {
            let data = dict(try await BiliSession.shared.send(
                "/x/web-interface/dynamic/region",
                params: ["rid": "3", "pn": String(page), "ps": String(pageSize)]
            ))
            let list = array(data["archives"])
            if !list.isEmpty { return list.map(parse) }
        } catch {
            // 落回通用推荐。
        }
        let fallback = dict(try await BiliSession.shared.send(
            "/x/web-interface/wbi/index/top/feed/rcmd",
            params: [
                "ps": String(pageSize),
                "fresh_idx": String(page),
                "fresh_idx_1h": String(page),
                "feed_version": "V8",
            ]
        ))
        return array(fallback["item"]).compactMap { row in
            let video = parse(row)
            return video.bvid.isEmpty ? nil : video
        }
    }

    static func popular(pageSize: Int = 10, page: Int = 1) async throws -> [VideoInfo] {
        let data = dict(try await BiliSession.shared.send(
            "/x/web-interface/popular",
            params: ["ps": String(pageSize), "pn": String(page)]
        ))
        return array(data["list"]).map(parse)
    }
}

// MARK: - 音乐中心

struct MusicSong: Identifiable, Hashable, Sendable {
    var id: String { bvid }
    var bvid: String
    var aid: String
    var cid: String
    var title: String
    var artist: String
    var coverUrl: String
    var album: String
    var publishTime: String?

    var track: Track {
        Track(
            id: bvid,
            title: title,
            artist: artist,
            albumTitle: album.isEmpty ? nil : album,
            coverUrl: coverUrl,
            videoUrl: "https://www.bilibili.com/video/\(bvid)",
            bvid: bvid,
            aid: aid.isEmpty ? nil : aid,
            cid: cid.isEmpty ? nil : cid
        )
    }
}

enum BiliMusicAPI {
    private static func map(_ row: [String: Any], allowPseudoBvid: Bool) -> MusicSong? {
        let related = dict(row["related_archive"])
        let playable = string(related["bvid"])
        let topBvid = string(row["bvid"])
        let bvid = playable.isEmpty ? topBvid : playable
        guard !bvid.isEmpty else { return nil }
        guard allowPseudoBvid || !playable.isEmpty else { return nil }

        return MusicSong(
            bvid: bvid,
            aid: string(row["aid"]),
            cid: string(row["cid"]),
            title: string(row["music_title"]),
            artist: string(row["author"]),
            coverUrl: normalizeBiliImageUrl(string(row["cover"])),
            album: string(row["album"]),
            publishTime: string(row["publish_time"]).nonEmpty
        )
    }

    /// 综合热歌榜（无需 WBI / csrf）。
    static func comprehensiveRank(pageSize: Int = 30) async throws -> [MusicSong] {
        let data = dict(try await BiliSession.shared.send(
            "/x/centralization/interface/music/comprehensive/web/rank",
            params: ["pn": "1", "ps": String(pageSize)]
        ))
        return array(data["list"]).compactMap { map($0, allowPseudoBvid: false) }
    }

    static func newSongs() async throws -> [MusicSong] {
        let data = dict(try await BiliSession.shared.send("/x/centralization/interface/new/music"))
        return array(data["list"]).compactMap { map($0, allowPseudoBvid: true) }
    }

    // MARK: 视频页音乐元数据
    //
    // 视频页会用「发现《曲名》」标注 BGM，并带 music_id。抓取该页与
    // bgm/detail 后可把视频标题替换为真正的曲名/歌手/专辑。

    private static let metadataCacheTTL: TimeInterval = 5 * 60
    private static let pageCacheTTL: TimeInterval = 10 * 60

    private static var metadataCache: (at: Date, items: [MusicSong])?
    private static var pageCache: [String: (at: Date, value: BiliMusicMetadata?)] = [:]
    private static let cacheLock = NSLock()

    private static func cachedMetadata() -> (at: Date, items: [MusicSong])? {
        cacheLock.lock(); defer { cacheLock.unlock() }
        return metadataCache
    }

    private static func storeMetadata(_ value: (at: Date, items: [MusicSong])) {
        cacheLock.lock(); defer { cacheLock.unlock() }
        metadataCache = value
    }

    private static func cachedPage(_ key: String) -> (at: Date, value: BiliMusicMetadata?)? {
        cacheLock.lock(); defer { cacheLock.unlock() }
        return pageCache[key]
    }

    private static func storePage(_ key: String, _ value: (at: Date, value: BiliMusicMetadata?)) {
        cacheLock.lock(); defer { cacheLock.unlock() }
        pageCache[key] = value
    }

    struct BiliMusicMetadata: Hashable, Sendable {
        var title: String?
        var artist: String?
        var albumTitle: String?
        var coverUrl: String?
    }

    static func metadata(for track: Track) async -> BiliMusicMetadata? {
        if let page = await pageMetadata(for: track) { return page }

        let items = await cachedMusicMetadata()
        guard let matched = match(items, track: track) else { return nil }
        return BiliMusicMetadata(
            title: matched.title,
            artist: matched.artist,
            albumTitle: matched.album.isEmpty ? nil : matched.album,
            coverUrl: matched.coverUrl
        )
    }

    private static func cachedMusicMetadata() async -> [MusicSong] {
        if let cached = cachedMetadata(), Date().timeIntervalSince(cached.at) < metadataCacheTTL {
            return cached.items
        }

        async let rank = try? comprehensiveRank(pageSize: 60)
        async let fresh = try? newSongs()
        let items = ((await rank) ?? []) + ((await fresh) ?? [])

        var seen = Set<String>()
        let unique = items.filter { item in
            let key = "\(item.bvid):\(item.aid):\(item.cid)"
            return seen.insert(key).inserted
        }
        storeMetadata((Date(), unique))
        return unique
    }

    private static func match(_ items: [MusicSong], track: Track) -> MusicSong? {
        if let cid = track.cid, !cid.isEmpty {
            return items.first { $0.cid == cid }
        }
        if !track.bvid.isEmpty {
            let matches = items.filter { $0.bvid == track.bvid }
            if matches.count == 1 { return matches[0] }
        }
        if let aid = track.aid, !aid.isEmpty {
            let matches = items.filter { $0.aid == aid }
            if matches.count == 1 { return matches[0] }
        }
        return nil
    }

    private static func pageMetadata(for track: Track) async -> BiliMusicMetadata? {
        guard !track.bvid.isEmpty else { return nil }
        let pageURL = videoPageURL(for: track)

        if let cached = cachedPage(pageURL), Date().timeIntervalSince(cached.at) < pageCacheTTL {
            return cached.value
        }

        do {
            let html = try await BiliSession.shared.sendText(pageURL, referer: "https://www.bilibili.com")
            var metadata = parsePageMetadata(html)
            if let musicID = musicID(from: html), !musicID.isEmpty {
                if let detail = try? await bgmDetail(musicID: musicID) {
                    metadata = merge(metadata, detail)
                }
            }
            storePage(pageURL, (Date(), metadata))
            return metadata
        } catch {
            storePage(pageURL, (Date(), nil))
            return nil
        }
    }

    private static func videoPageURL(for track: Track) -> String {
        if !track.videoUrl.isEmpty,
           let comps = URLComponents(string: track.videoUrl),
           let p = comps.queryItems?.first(where: { $0.name == "p" })?.value {
            return "https://www.bilibili.com/video/\(track.bvid)/?p=\(p)"
        }
        return "https://www.bilibili.com/video/\(track.bvid)/"
    }

    private static func parsePageMetadata(_ html: String) -> BiliMusicMetadata? {
        if let title = html.firstCapture(#"发现\s*《([^》]{1,80})》"#) {
            return BiliMusicMetadata(title: title)
        }
        return nil
    }

    private static func musicID(from html: String) -> String? {
        html.firstCapture(#""music_id"\s*:\s*"([^"]+)""#)
    }

    private static func bgmDetail(musicID: String) async throws -> BiliMusicMetadata {
        let data = dict(try await BiliSession.shared.send(
            "/x/copyright-music-publicity/bgm/detail",
            params: ["music_id": musicID, "relation_from": "bgm_page"]
        ))
        let artists = array(data["artists_list"])
            .map { string($0["name"]) }
            .filter { !$0.isEmpty }
        let artist = artists.isEmpty
            ? string(data["origin_artist_list"]).nonEmpty ?? string(data["origin_artist"])
            : artists.joined(separator: "、")
        return BiliMusicMetadata(
            title: string(data["music_title"]).nonEmpty,
            artist: artist,
            albumTitle: string(data["album"]).nonEmpty,
            coverUrl: normalizeBiliImageUrl(string(data["mv_cover"]))
        )
    }

    private static func merge(_ base: BiliMusicMetadata?, _ detail: BiliMusicMetadata?) -> BiliMusicMetadata? {
        guard base != nil || detail != nil else { return nil }
        return BiliMusicMetadata(
            title: detail?.title ?? base?.title,
            artist: detail?.artist ?? base?.artist,
            albumTitle: detail?.albumTitle ?? base?.albumTitle,
            coverUrl: detail?.coverUrl ?? base?.coverUrl
        )
    }
}

// MARK: - 收藏夹

struct FavoriteFolder: Identifiable, Hashable, Sendable {
    var id: Int
    var title: String
    var mediaCount: Int
    var coverUrl: String
    var description: String
    var updatedAt: Int
}

enum BiliFavoriteAPI {
    static func folders(mid: Int) async throws -> [FavoriteFolder] {
        let data = dict(try await BiliSession.shared.send(
            "/x/v3/fav/folder/created/list-all",
            params: ["up_mid": String(mid)]
        ))
        return array(data["list"]).map { row in
            FavoriteFolder(
                id: int(row["id"]),
                title: string(row["title"]).nonEmpty ?? "未命名收藏夹",
                mediaCount: int(row["media_count"]),
                coverUrl: normalizeBiliImageUrl(string(row["cover"])),
                description: string(row["intro"]),
                updatedAt: int(row["mtime"])
            )
        }
    }

    static func folderTracks(mediaID: Int, page: Int = 1, pageSize: Int = 40) async throws
        -> (info: FavoriteFolder?, tracks: [Track], hasMore: Bool) {
        let data = dict(try await BiliSession.shared.send(
            "/x/v3/fav/resource/list",
            params: [
                "media_id": String(mediaID),
                "pn": String(page),
                "ps": String(pageSize),
                "keyword": "",
                "order": "mtime",
                "type": "0",
                "tid": "0",
                "platform": "web",
            ]
        ))
        let tracks = array(data["medias"]).compactMap { row -> Track? in
            let bvid = string(row["bvid"]).nonEmpty ?? string(row["bv_id"])
            guard !bvid.isEmpty else { return nil }
            let upper = dict(row["upper"])
            return Track(
                id: "bili-fav-\(mediaID)-\(bvid)",
                title: string(row["title"]).nonEmpty ?? "未命名视频",
                artist: string(upper["name"]).nonEmpty ?? "Bilibili 用户",
                coverUrl: normalizeBiliImageUrl(string(row["cover"])),
                duration: parseDuration(row["duration"]),
                videoUrl: "https://www.bilibili.com/video/\(bvid)",
                bvid: bvid,
                aid: String(int(row["id"])),
                playCount: int(dict(row["cnt_info"])["play"])
            )
        }

        let rawInfo = dict(data["info"])
        let info = rawInfo.isEmpty ? nil : FavoriteFolder(
            id: int(rawInfo["id"]),
            title: string(rawInfo["title"]).nonEmpty ?? "未命名收藏夹",
            mediaCount: int(rawInfo["media_count"]).nonZero ?? tracks.count,
            coverUrl: normalizeBiliImageUrl(string(rawInfo["cover"])).nonEmpty
                ?? tracks.first(where: { !$0.coverUrl.isEmpty })?.coverUrl ?? "",
            description: string(rawInfo["intro"]),
            updatedAt: int(rawInfo["mtime"])
        )
        return (info, tracks, (data["has_more"] as? Bool) ?? false)
    }

    /// 写入官方收藏夹。需要登录且携带 CSRF token。
    static func addToFolder(aid: Int, mediaID: Int) async throws {
        guard let csrf = BiliSession.shared.csrfToken else { throw BiliError.notLoggedIn }
        let body = [
            "rid": String(aid),
            "type": "2",
            "add_media_ids": String(mediaID),
            "del_media_ids": "",
            "csrf": csrf,
        ]
        let encoded = body.map { "\($0.key)=\($0.value)" }.joined(separator: "&")
        _ = try await BiliSession.shared.send(
            "/x/v3/fav/resource/deal",
            method: "POST",
            body: Data(encoded.utf8),
            formEncoded: true
        )
    }
}

// MARK: - 官方历史记录

struct HistoryCursor: Codable, Hashable, Sendable {
    var max: Int = 0
    var viewAt: Int = 0
    var business: String = ""
}

enum BiliHistoryAPI {
    static func cursor(_ cursor: HistoryCursor, pageSize: Int = 30) async throws
        -> (tracks: [Track], cursor: HistoryCursor, hasMore: Bool) {
        let data = dict(try await BiliSession.shared.send(
            "/x/web-interface/history/cursor",
            params: [
                "max": String(cursor.max),
                "view_at": String(cursor.viewAt),
                "business": cursor.business,
                "ps": String(pageSize),
            ]
        ))

        let tracks = array(data["list"]).compactMap { row -> Track? in
            let history = dict(row["history"])
            let business = string(history["business"])
            guard business.isEmpty || business == "archive" else { return nil }
            let bvid = string(history["bvid"])
            guard !bvid.isEmpty else { return nil }
            return Track(
                id: "bili-history-\(bvid)",
                title: string(row["title"]).nonEmpty ?? "未命名视频",
                artist: string(row["author_name"]).nonEmpty ?? "Bilibili 用户",
                coverUrl: normalizeBiliImageUrl(string(row["cover"])),
                duration: parseDuration(row["duration"]),
                videoUrl: "https://www.bilibili.com/video/\(bvid)",
                bvid: bvid,
                aid: String(int(history["oid"])),
                cid: String(int(history["cid"]))
            )
        }

        let raw = dict(data["cursor"])
        let next = HistoryCursor(
            max: int(raw["max"]),
            viewAt: int(raw["view_at"]),
            business: string(raw["business"])
        )
        let hasMore = !tracks.isEmpty && (next.max != 0 || next.viewAt != 0)
        return (tracks, next, hasMore)
    }
}

// MARK: - 关注动态（播客）

struct DynamicVideo: Identifiable, Hashable, Sendable {
    var id: String
    var bvid: String
    var aid: String
    var cid: String
    var title: String
    var coverUrl: String
    var duration: TimeInterval
    var playCount: Int
    var author: String
    var authorMid: Int
    var publishedAt: Int
    var audioUrl: String?

    var track: Track {
        Track(
            id: "dynamic-\(bvid)",
            title: title,
            artist: author,
            coverUrl: coverUrl,
            duration: duration,
            videoUrl: "https://www.bilibili.com/video/\(bvid)",
            bvid: bvid,
            audioUrl: audioUrl,
            aid: aid.isEmpty ? nil : aid,
            cid: cid.isEmpty ? nil : cid,
            playCount: playCount
        )
    }
}

enum BiliDynamicAPI {
    static func followingVideos(pageSize: Int = 20, offset: String = "") async throws
        -> (videos: [DynamicVideo], hasMore: Bool, offset: String) {
        let data = dict(try await BiliSession.shared.send(
            "/x/polymer/web-dynamic/v1/feed/all",
            params: [
                "type": "video",
                "timezone_offset": "-480",
                "features": "itemOpusStyle,listOnlyfans,opusBigCover,onlyfansVote,decorationCard",
                "offset": offset,
            ]
        ))
        let user = BiliSession.shared.currentUser
        let videos = array(data["items"]).compactMap { row -> DynamicVideo? in
            let modules = dict(row["modules"])
            let major = dict(dict(modules["module_dynamic"])["major"])
            let archive = dict(major["archive"])
            let author = dict(modules["module_author"])
            let bvid = string(archive["bvid"])
            guard !bvid.isEmpty else { return nil }
            return DynamicVideo(
                id: string(row["id_str"]).nonEmpty ?? bvid,
                bvid: bvid,
                aid: string(archive["aid"]),
                cid: string(archive["cid"]),
                title: string(archive["title"]).nonEmpty ?? "未命名视频",
                coverUrl: normalizeBiliImageUrl(string(archive["cover"])),
                duration: parseDuration(string(archive["duration_text"])),
                playCount: parseCountText(string(dict(archive["stat"])["play"])),
                author: string(author["name"]).nonEmpty ?? (user.uname.isEmpty ? "Bilibili 用户" : user.uname),
                authorMid: int(author["mid"]).nonZero ?? user.mid,
                publishedAt: int(author["pub_ts"])
            )
        }.prefix(pageSize).map { $0 }

        return (videos, (data["has_more"] as? Bool) ?? false, string(data["offset"]))
    }

    /// 动态接口里的播放量是 `12.3万` 这样的文本。
    private static func parseCountText(_ text: String) -> Int {
        let trimmed = text.trimmingCharacters(in: .whitespaces)
        if trimmed.hasSuffix("万") {
            return Int((Double(trimmed.dropLast()) ?? 0) * 10_000)
        }
        if trimmed.hasSuffix("亿") {
            return Int((Double(trimmed.dropLast()) ?? 0) * 100_000_000)
        }
        return int(trimmed)
    }
}

// MARK: - 评论

struct VideoComment: Identifiable, Hashable, Sendable {
    var id: Int
    var author: String
    var avatar: String
    var message: String
    var like: Int
    var createdAt: Int
}

enum BiliCommentAPI {
    static func comments(aid: Int, page: Int = 1, pageSize: Int = 20) async throws
        -> (items: [VideoComment], total: Int) {
        guard aid > 0 else { return ([], 0) }
        let data = dict(try await BiliSession.shared.send(
            "/x/v2/reply",
            params: ["type": "1", "oid": String(aid), "pn": String(page), "ps": String(pageSize), "sort": "2"]
        ))
        let items = array(data["replies"]).map { row -> VideoComment in
            let member = dict(row["member"])
            return VideoComment(
                id: int(row["rpid"]),
                author: string(member["uname"]),
                avatar: normalizeBiliImageUrl(string(member["avatar"])),
                message: string(dict(row["content"])["message"]),
                like: int(row["like"]),
                createdAt: int(row["ctime"])
            )
        }
        return (items, int(dict(data["page"])["count"]))
    }
}

// MARK: - 扫码登录

enum BiliLoginAPI {
    struct QRCode: Hashable, Sendable {
        var url: String
        var key: String
    }

    enum PollStatus: Hashable, Sendable {
        case pending          // 86100 未扫码
        case scanned          // 86090 已扫码未确认
        case confirmed(url: String)
        case expired          // 86038 已过期
        case failed(String)
    }

    static func generateQRCode() async throws -> QRCode {
        guard let value = try await BiliSession.shared.send(
            "/x/passport-login/web/qrcode/generate",
            base: BiliEndpoints.passport,
            referer: "https://passport.bilibili.com/login"
        ) as? [String: Any] else {
            throw BiliError.decode("二维码接口返回异常")
        }
        return QRCode(url: string(value["url"]), key: string(value["qrcode_key"]))
    }

    /// 轮询扫码状态。登录成功时服务端会下发 Cookie，需要在此吸收。
    static func poll(key: String) async throws -> PollStatus {
        let urlString = BiliEndpoints.passport + "/x/passport-login/web/qrcode/poll?qrcode_key=" + key
        guard let url = URL(string: urlString) else { throw BiliError.transport("非法轮询地址") }
        var request = URLRequest(url: url)
        request.setValue("https://passport.bilibili.com/login", forHTTPHeaderField: "Referer")

        let (data, response) = try await URLSession.shared.data(for: request)
        if let http = response as? HTTPURLResponse {
            BiliSession.shared.absorb(cookiesFrom: http, url: url)
        }
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw BiliError.decode("扫码轮询返回非 JSON")
        }
        let payload = dict(json["data"])
        let code = int(payload["code"]).nonZero ?? int(json["code"])
        switch code {
        case 86100: return .pending
        case 86090: return .scanned
        case 0: return .confirmed(url: BiliSession.shared.cookie(named: "SESSDATA") == nil ? "" : string(payload["url"]))
        case 86038: return .expired
        default: return .failed(string(payload["message"]).nonEmpty ?? string(json["message"]))
        }
    }
}

private extension Int {
    /// `0` 与 `nil` 在解析接口字段时都表示「缺失」，统一转成 nil。
    var nonZero: Int? { self == 0 ? nil : self }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }

    /// 返回第一个捕获组的内容。用于页面解析。
    func firstCapture(_ pattern: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
        let range = NSRange(startIndex..<endIndex, in: self)
        guard let match = regex.firstMatch(in: self, range: range) else { return nil }
        let captured = match.numberOfRanges > 1 ? match.range(at: 1) : match.range
        guard let captureRange = Range(captured, in: self) else { return nil }
        let value = String(self[captureRange]).trimmingCharacters(in: .whitespacesAndNewlines)
        return value.isEmpty ? nil : value
    }
}
