import Foundation

/// 统一曲目模型。对应 Electron 端 `src/types/index.ts` 的 Track。
struct Track: Identifiable, Codable, Hashable, Sendable {
    var id: String
    var title: String
    var artist: String
    var albumTitle: String?
    var coverUrl: String
    var duration: TimeInterval
    var videoUrl: String
    var bvid: String
    var audioUrl: String?
    /// 音乐中心曲目的顶层 avid+cid：bvid 稿件不存在（-404）时回退直取音乐流。
    var aid: String?
    var cid: String?
    var playCount: Int
    var isLiked: Bool
    var likedAt: String?
    /// 仅用于下载过程，不进入资料库或 WebDAV 同步。
    var audioMimeType: String?

    init(
        id: String,
        title: String,
        artist: String,
        albumTitle: String? = nil,
        coverUrl: String = "",
        duration: TimeInterval = 0,
        videoUrl: String = "",
        bvid: String = "",
        audioUrl: String? = nil,
        aid: String? = nil,
        cid: String? = nil,
        playCount: Int = 0,
        isLiked: Bool = false,
        likedAt: String? = nil,
        audioMimeType: String? = nil
    ) {
        self.id = id
        self.title = title
        self.artist = artist
        self.albumTitle = albumTitle
        self.coverUrl = coverUrl
        self.duration = duration
        self.videoUrl = videoUrl
        self.bvid = bvid
        self.audioUrl = audioUrl
        self.aid = aid
        self.cid = cid
        self.playCount = playCount
        self.isLiked = isLiked
        self.likedAt = likedAt
        self.audioMimeType = audioMimeType
    }

    private enum CodingKeys: String, CodingKey {
        case id, title, artist, albumTitle, coverUrl, duration, videoUrl, bvid
        case audioUrl, aid, cid, playCount, isLiked, likedAt, audioMimeType
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        artist = try c.decodeIfPresent(String.self, forKey: .artist) ?? ""
        albumTitle = try c.decodeIfPresent(String.self, forKey: .albumTitle)
        coverUrl = try c.decodeIfPresent(String.self, forKey: .coverUrl) ?? ""
        duration = try c.decodeIfPresent(TimeInterval.self, forKey: .duration) ?? 0
        videoUrl = try c.decodeIfPresent(String.self, forKey: .videoUrl) ?? ""
        bvid = try c.decodeIfPresent(String.self, forKey: .bvid) ?? ""
        audioUrl = try c.decodeIfPresent(String.self, forKey: .audioUrl)
        aid = Self.flexibleString(c, key: .aid)
        cid = Self.flexibleString(c, key: .cid)
        playCount = try c.decodeIfPresent(Int.self, forKey: .playCount) ?? 0
        isLiked = try c.decodeIfPresent(Bool.self, forKey: .isLiked) ?? false
        likedAt = try c.decodeIfPresent(String.self, forKey: .likedAt)
        audioMimeType = try c.decodeIfPresent(String.self, forKey: .audioMimeType)
    }

    private static func flexibleString(
        _ container: KeyedDecodingContainer<CodingKeys>,
        key: CodingKeys
    ) -> String? {
        if let value = try? container.decodeIfPresent(String.self, forKey: key) {
            return value
        }
        if let value = try? container.decodeIfPresent(Int.self, forKey: key) {
            return String(value)
        }
        return nil
    }
}

struct Playlist: Identifiable, Codable, Hashable, Sendable {
    var id: String
    var name: String
    var description: String
    var coverUrl: String
    var tracks: [Track]
    var createdAt: String
    var updatedAt: String

    private enum CodingKeys: String, CodingKey {
        case id, name, description, coverUrl, tracks, createdAt, updatedAt
    }

    init(
        id: String,
        name: String,
        description: String,
        coverUrl: String,
        tracks: [Track],
        createdAt: String,
        updatedAt: String
    ) {
        self.id = id
        self.name = name
        self.description = description
        self.coverUrl = coverUrl
        self.tracks = tracks
        self.createdAt = createdAt
        self.updatedAt = updatedAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? "未命名歌单"
        description = try c.decodeIfPresent(String.self, forKey: .description) ?? ""
        coverUrl = try c.decodeIfPresent(String.self, forKey: .coverUrl) ?? ""
        tracks = try c.decodeIfPresent([Track].self, forKey: .tracks) ?? []
        createdAt = try c.decodeIfPresent(String.self, forKey: .createdAt) ?? ""
        updatedAt = try c.decodeIfPresent(String.self, forKey: .updatedAt) ?? createdAt
    }
}

/// 删除墓碑：双向同步时区分「在此端删除」与「此端从未有过」，避免删除项被对端复活。
struct Tombstone: Codable, Hashable, Sendable {
    var id: String
    var deletedAt: String
}

enum ThemeMode: String, Codable, CaseIterable, Sendable {
    case light, dark, system

    var label: String {
        switch self {
        case .light: "浅色"
        case .dark: "深色"
        case .system: "跟随系统"
        }
    }
}

enum RepeatMode: String, Codable, Sendable {
    case none, one, all
}

enum SidebarState: String, Codable, CaseIterable, Sendable {
    case expanded, collapsed, auto

    var label: String {
        switch self {
        case .expanded: "展开"
        case .collapsed: "折叠"
        case .auto: "自动"
        }
    }
}

enum AudioQuality: String, Codable, CaseIterable, Sendable {
    case standard = "标准"
    case high = "高品质"
    case lossless = "无损"
}

struct AppSettings: Codable, Hashable, Sendable {
    var theme: ThemeMode = .system
    var sidebarState: SidebarState = .auto
    var playQuality: AudioQuality = .high
    var downloadQuality: AudioQuality = .high
    var downloadDir: String = ""
    var autoPlay: Bool = true
    var showLyrics: Bool = true
    var autoSync: Bool = true

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        theme = (try? c.decodeIfPresent(ThemeMode.self, forKey: .theme)) ?? .system
        sidebarState = (try? c.decodeIfPresent(SidebarState.self, forKey: .sidebarState)) ?? .auto
        playQuality = (try? c.decodeIfPresent(AudioQuality.self, forKey: .playQuality)) ?? .high
        downloadQuality = (try? c.decodeIfPresent(AudioQuality.self, forKey: .downloadQuality)) ?? .high
        downloadDir = (try? c.decodeIfPresent(String.self, forKey: .downloadDir)) ?? ""
        autoPlay = (try? c.decodeIfPresent(Bool.self, forKey: .autoPlay)) ?? true
        showLyrics = (try? c.decodeIfPresent(Bool.self, forKey: .showLyrics)) ?? true
        autoSync = (try? c.decodeIfPresent(Bool.self, forKey: .autoSync)) ?? true
    }
}

struct UserInfo: Codable, Hashable, Sendable {
    var isLogin: Bool = false
    var mid: Int = 0
    var uname: String = ""
    var face: String = ""
    var vipType: Int = 0
    var vipStatus: Int = 0
}

/// 侧边栏导航项。iOS 与 macOS 共用同一份路由定义。
enum NavSection: String, CaseIterable, Identifiable, Sendable {
    case discover, recommend, podcasts, categories
    case recent, history, favorites, downloads
    case playlists
    /// 搜索结果不是常驻导航项，只在主动搜索时进入。
    case search
    case settings

    var id: String { rawValue }

    var groupTitle: String {
        switch self {
        case .discover, .recommend, .podcasts, .categories: "Bili Music"
        case .recent, .history, .favorites, .downloads: "资料库"
        case .playlists: "歌单"
        case .search: "搜索"
        case .settings: "设置"
        }
    }

    var label: String {
        switch self {
        case .discover: "发现"
        case .recommend: "推荐"
        case .podcasts: "播客"
        case .categories: "分类"
        case .recent: "最近播放"
        case .history: "历史记录"
        case .favorites: "我喜欢"
        case .downloads: "本地下载"
        case .playlists: "所有歌单"
        case .search: "搜索"
        case .settings: "设置"
        }
    }

    var symbol: String {
        switch self {
        case .discover: "house.fill"
        case .recommend: "sparkles"
        case .podcasts: "dot.radiowaves.left.and.right"
        case .categories: "square.grid.2x2.fill"
        case .recent: "clock.fill"
        case .history: "clock.arrow.circlepath"
        case .favorites: "heart.fill"
        case .downloads: "arrow.down.circle.fill"
        case .playlists: "music.note.list"
        case .search: "magnifyingglass"
        case .settings: "gearshape"
        }
    }

    static let groups: [(title: String, items: [NavSection])] = [
        ("Bili Music", [.discover, .recommend, .podcasts, .categories]),
        ("资料库", [.recent, .history, .favorites, .downloads]),
        ("歌单", [.playlists]),
    ]
}

/// 搜索结果里的一条视频。
struct SearchItem: Identifiable, Hashable, Sendable {
    var id: String { bvid }
    var bvid: String
    var aid: Int
    var title: String
    var author: String
    var play: Int
    var duration: TimeInterval
    var pic: String

    var track: Track {
        Track(
            id: bvid,
            title: title,
            artist: author,
            coverUrl: pic,
            duration: duration,
            videoUrl: "https://www.bilibili.com/video/\(bvid)",
            bvid: bvid,
            aid: String(aid),
            playCount: play
        )
    }
}

struct UpUser: Identifiable, Hashable, Sendable {
    var id: Int { mid }
    var mid: Int
    var name: String
    var sign: String
    var fans: Int
    var videos: Int
    var avatar: String
}
