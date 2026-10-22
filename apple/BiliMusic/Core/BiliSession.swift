import Foundation
import CryptoKit

enum BiliError: LocalizedError {
    case api(code: Int, message: String, path: String)
    case transport(String)
    case notLoggedIn
    case decode(String)
    case unsupported(String)

    var errorDescription: String? {
        switch self {
        case .api(let code, let message, let path):
            "B站接口错误 [\(code)]：\(message)（\(path)）"
        case .transport(let message):
            "网络请求失败：\(message)"
        case .notLoggedIn:
            "需要先登录 Bilibili"
        case .decode(let message):
            "数据解析失败：\(message)"
        case .unsupported(let message):
            message
        }
    }
}

/// 登录态变化会广播给所有观察者（侧边栏、资料库缓存等）。
extension Notification.Name {
    static let biliAuthChanged = Notification.Name("bilimusic.auth.changed")
    static let biliPlaylistsChanged = Notification.Name("bilimusic.playlists.changed")
    static let biliFavoritesChanged = Notification.Name("bilimusic.favorites.changed")
    static let biliPlayerStateChanged = Notification.Name("bilimusic.player.changed")
    static let biliSettingsChanged = Notification.Name("bilimusic.settings.changed")
    static let biliDownloadsChanged = Notification.Name("bilimusic.downloads.changed")
    static let biliSyncChanged = Notification.Name("bilimusic.sync.changed")
}

/// 直接访问 Bilibili 接口的会话层。
///
/// Electron 版靠主进程 `webRequest` 注入 Referer/Origin 并回写 CORS 头来绕过限制，
/// 原生端没有这层，改为在 URLSessionConfiguration 里统一注入 Referer、
/// 浏览器 UA 与 Cookie，并让 cookie 存进共享存储以便扫码登录后复用。
final class BiliSession: NSObject, @unchecked Sendable {
    static let shared = BiliSession()

    private static let userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
        + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

    private let lock = NSLock()
    private var _user: UserInfo = UserInfo()
    private var wbiKeys: (imgKey: String, subKey: String, fetchedAt: Date)?
    private var wbiTask: Task<(String, String), Error>?
    private var cookieBootstrapTask: Task<Void, Never>?
    private var lastCookieBootstrapAt: Date?

    private lazy var session: URLSession = {
        let config = URLSessionConfiguration.default
        config.httpShouldSetCookies = true
        config.httpCookieAcceptPolicy = .always
        config.httpCookieStorage = HTTPCookieStorage.shared
        config.requestCachePolicy = .useProtocolCachePolicy
        config.urlCache = URLCache(
            memoryCapacity: 8 * 1024 * 1024,
            diskCapacity: 32 * 1024 * 1024,
            directory: nil
        )
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 45
        config.httpAdditionalHeaders = [
            "Referer": "https://www.bilibili.com",
            "Origin": "https://www.bilibili.com",
            "User-Agent": Self.userAgent,
            "Accept": "application/json, text/plain, */*",
            "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
        ]
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 6
        return URLSession(configuration: config, delegate: nil, delegateQueue: queue)
    }()

    /// 供外部（如 AVPlayer 拉取音视频流）复用的请求头。
    static var streamHeaders: [String: String] {
        [
            "Referer": "https://www.bilibili.com",
            "Origin": "https://www.bilibili.com",
            "User-Agent": userAgent,
        ]
    }

    private override init() {
        super.init()
    }

    /// 首次请求前访问首页，取得 B 站风控所需的 buvid3 / b_nut。
    ///
    /// 排行和推荐接口对没有站点 Cookie 的新会话会返回 -352 / -412；
    /// nav 等接口虽然可用，却不会下发这些 Cookie，所以必须单独预热。
    private func beginCookieBootstrap() -> Task<Void, Never>? {
        lock.lock()
        defer { lock.unlock() }
        if let task = cookieBootstrapTask { return task }
        if let last = lastCookieBootstrapAt, Date().timeIntervalSince(last) < 300 { return nil }
        lastCookieBootstrapAt = Date()
        let task = Task<Void, Never> { [weak self] in
            guard let self, let url = URL(string: "https://www.bilibili.com/") else { return }
            var request = URLRequest(url: url)
            request.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
            request.setValue("text/html,application/xhtml+xml", forHTTPHeaderField: "Accept")
            request.setValue("zh-CN,zh;q=0.9,en;q=0.8", forHTTPHeaderField: "Accept-Language")
            if let (_, response) = try? await self.session.data(for: request),
               let http = response as? HTTPURLResponse {
                self.absorb(cookiesFrom: http, url: url)
            }
            self.finishCookieBootstrap()
        }
        cookieBootstrapTask = task
        return task
    }

    private func finishCookieBootstrap() {
        lock.lock()
        cookieBootstrapTask = nil
        lock.unlock()
    }

    private func bootstrapWebCookiesIfNeeded() async {
        if cookie(named: "buvid3") != nil, cookie(named: "b_nut") != nil { return }
        guard let task = beginCookieBootstrap() else { return }
        await task.value
    }

    // MARK: - 登录态

    var currentUser: UserInfo {
        lock.lock(); defer { lock.unlock() }
        return _user
    }

    var isLoggedIn: Bool {
        currentUser.isLogin
    }

    func apply(user: UserInfo) {
        lock.lock()
        _user = user
        lock.unlock()
        NotificationCenter.default.post(name: .biliAuthChanged, object: nil)
    }

    var cookieHeader: String {
        cookies(for: "https://api.bilibili.com")
            .map { "\($0.name)=\($0.value)" }
            .joined(separator: "; ")
    }

    func cookies(for urlString: String) -> [HTTPCookie] {
        guard let url = URL(string: urlString) else { return [] }
        return HTTPCookieStorage.shared.cookies(for: url) ?? []
    }

    func cookie(named name: String) -> String? {
        cookies(for: "https://www.bilibili.com").first { $0.name == name }?.value
    }

    var csrfToken: String? { cookie(named: "bili_jct") }

    func clearLoginCookies() {
        guard let store = HTTPCookieStorage.shared.cookies else { return }
        for cookie in store where cookie.domain.contains("bilibili.com") {
            HTTPCookieStorage.shared.deleteCookie(cookie)
        }
        apply(user: UserInfo())
    }

    /// 把登录接口返回的 Set-Cookie 写进共享存储。
    func absorb(cookiesFrom response: HTTPURLResponse, url: URL) {
        let headerFields = response.allHeaderFields
        let httpCookies = HTTPCookie.cookies(withResponseHeaderFields: headerFields as? [String: String] ?? [:], for: url)
        for cookie in httpCookies {
            HTTPCookieStorage.shared.setCookie(cookie)
        }
    }

    // MARK: - 请求

    private func buildRequest(
        _ path: String,
        base: String,
        params: [String: String],
        referer: String?,
        method: String,
        body: Data?,
        formEncoded: Bool
    ) throws -> URLRequest {
        guard var comps = URLComponents(string: base + path) else {
            throw BiliError.transport("非法地址 \(base + path)")
        }
        if !params.isEmpty {
            comps.queryItems = params
                .sorted { $0.key < $1.key }
                .map { URLQueryItem(name: $0.key, value: $0.value) }
        }
        guard let url = comps.url else {
            throw BiliError.transport("非法地址 \(base + path)")
        }

        var request = URLRequest(url: url)
        request.httpMethod = method
        if let referer {
            request.setValue(referer, forHTTPHeaderField: "Referer")
        }
        // B站写接口要求 CSRF token 与 Cookie 同时存在。
        if let csrf = csrfToken {
            request.setValue(csrf, forHTTPHeaderField: "X-Csrf-Token")
        }
        if let body {
            request.httpBody = body
            if formEncoded {
                request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            } else {
                request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            }
        }
        return request
    }

    func send(
        _ path: String,
        base: String = BiliEndpoints.api,
        params: [String: String] = [:],
        referer: String? = nil,
        method: String = "GET",
        body: Data? = nil,
        formEncoded: Bool = false,
        allowNonZeroCode: Bool = false
    ) async throws -> Any {
        let request = try buildRequest(
            path, base: base, params: params,
            referer: referer, method: method, body: body, formEncoded: formEncoded
        )
        return try await perform(request, path: path, allowNonZeroCode: allowNonZeroCode)
    }

    /// 直接请求一个完整 URL（B站页面抓取、音乐中心等场景）。
    func sendRaw(
        _ urlString: String,
        params: [String: String] = [:],
        referer: String? = nil,
        allowNonZeroCode: Bool = false
    ) async throws -> Any {
        guard var comps = URLComponents(string: urlString) else {
            throw BiliError.transport("非法地址 \(urlString)")
        }
        if !params.isEmpty {
            let existing = comps.queryItems ?? []
            comps.queryItems = existing + params.map { URLQueryItem(name: $0.key, value: $0.value) }
        }
        var request = URLRequest(url: comps.url!)
        if let referer { request.setValue(referer, forHTTPHeaderField: "Referer") }
        return try await perform(request, path: urlString, allowNonZeroCode: allowNonZeroCode)
    }

    func sendText(_ urlString: String, referer: String? = nil) async throws -> String {
        await bootstrapWebCookiesIfNeeded()
        var request = URLRequest(url: URL(string: urlString)!)
        if let referer { request.setValue(referer, forHTTPHeaderField: "Referer") }
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw BiliError.transport("无响应")
        }
        // 页面抓取时 B站可能下发新 cookie，需要同步。
        absorb(cookiesFrom: http, url: request.url!)
        guard (200..<300).contains(http.statusCode) else {
            throw BiliError.transport("HTTP \(http.statusCode)")
        }
        return String(decoding: data, as: UTF8.self)
    }

    private func perform(_ request: URLRequest, path: String, allowNonZeroCode: Bool) async throws -> Any {
        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch {
            throw BiliError.transport(error.localizedDescription)
        }
        if let http = response as? HTTPURLResponse, let url = request.url {
            absorb(cookiesFrom: http, url: url)
        }

        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            let preview = String(decoding: data.prefix(120), as: UTF8.self)
            throw BiliError.decode("非 JSON 响应：\(preview)")
        }
        let code = json["code"] as? Int ?? 0
        if code != 0 && !allowNonZeroCode {
            throw BiliError.api(code: code, message: json["message"] as? String ?? "未知错误", path: path)
        }
        return json["data"] ?? json
    }

    // MARK: - WBI 签名
    //
    // B站搜索、UP 主投稿、官方字幕等接口要求 WBI 签名：
    // w_rid = md5(按字典序排序的 query + mixinKey)，mixinKey 由 nav 返回的
    // img_key/sub_key 经固定置换表重排得到。密钥每日轮换，缓存 6 小时。

    private static let mixinKeyEncTab: [Int] = [
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
        33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13, 37, 48, 7, 16, 24, 55, 40, 61,
        26, 17, 0, 1, 60, 51, 30, 4, 22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36,
        20, 34, 44, 52,
    ]

    private func mixinKey(orig: String) -> String {
        let mapped = Self.mixinKeyEncTab.compactMap { index -> Character? in
            let chars = Array(orig)
            guard index < chars.count else { return nil }
            return chars[index]
        }
        return String(String(mapped).prefix(32))
    }

    private func cachedWBIKeys() -> (String, String)? {
        lock.lock(); defer { lock.unlock() }
        guard let cached = wbiKeys, Date().timeIntervalSince(cached.fetchedAt) < 6 * 3600 else { return nil }
        return (cached.imgKey, cached.subKey)
    }

    private func pendingWBITask() -> Task<(String, String), Error>? {
        lock.lock(); defer { lock.unlock() }
        return wbiTask
    }

    private func storeWBIKeys(_ imgKey: String, _ subKey: String) {
        lock.lock(); defer { lock.unlock() }
        wbiKeys = (imgKey, subKey, Date())
        wbiTask = nil
    }

    private func clearWBITask() {
        lock.lock(); defer { lock.unlock() }
        wbiTask = nil
    }

    private func installWBITask(_ task: Task<(String, String), Error>) {
        lock.lock(); defer { lock.unlock() }
        wbiTask = task
    }

    private func wbiKeys() async throws -> (String, String) {
        if let cached = cachedWBIKeys() { return cached }
        if let task = pendingWBITask() { return try await task.value }
        let task = Task<(String, String), Error> { [weak self] in
            guard let self else { throw BiliError.transport("会话已释放") }
            // 未登录时 nav 返回 -101，但 wbi_img 依然有效，故这里不校验 code。
            let json = try await self.rawJSON(path: "/x/web-interface/nav", base: BiliEndpoints.api, params: [:])
            let data = json["data"] as? [String: Any] ?? [:]
            let wbi = data["wbi_img"] as? [String: Any] ?? [:]
            let imgUrl = wbi["img_url"] as? String ?? ""
            let subUrl = wbi["sub_url"] as? String ?? ""
            func key(_ url: String) -> String {
                guard let last = url.split(separator: "/").last else { return "" }
                return String(last.split(separator: ".").first ?? "")
            }
            let imgKey = key(imgUrl)
            let subKey = key(subUrl)
            guard !imgKey.isEmpty, !subKey.isEmpty else {
                throw BiliError.decode("nav 未返回 wbi_img")
            }
            self.storeWBIKeys(imgKey, subKey)
            return (imgKey, subKey)
        }
        installWBITask(task)
        do {
            return try await task.value
        } catch {
            clearWBITask()
            throw error
        }
    }

    private func rawJSON(path: String, base: String, params: [String: String]) async throws -> [String: Any] {
        let request = try buildRequest(path, base: base, params: params, referer: nil, method: "GET", body: nil, formEncoded: false)
        let (data, _) = try await session.data(for: request)
        return (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
    }

    /// 返回已签名的 query 串（含 wts、w_rid）。
    func signedQuery(_ params: [String: String]) async throws -> String {
        let (imgKey, subKey) = try await wbiKeys()
        let mixin = mixinKey(orig: imgKey + subKey)
        var signed = params
        signed["wts"] = String(Int(Date().timeIntervalSince1970))

        let query = signed.keys.sorted().map { key in
            let raw = signed[key]!.replacingOccurrences(
                of: "[!'()*]", with: "", options: .regularExpression
            )
            return "\(urlEncode(key))=\(urlEncode(raw))"
        }.joined(separator: "&")

        let digest = Insecure.MD5.hash(data: Data((query + mixin).utf8))
        let rid = digest.map { String(format: "%02x", $0) }.joined()
        return "\(query)&w_rid=\(rid)"
    }

    /// 带签名的请求：把签名 query 原样拼到 path 后（不能经 URLComponents 再次编码）。
    func sendSigned(
        _ path: String,
        params: [String: String],
        referer: String? = nil,
        base: String = BiliEndpoints.api
    ) async throws -> Any {
        await bootstrapWebCookiesIfNeeded()
        let query = try await signedQuery(params)
        guard let url = URL(string: base + path + "?" + query) else {
            throw BiliError.transport("非法签名地址")
        }
        var request = URLRequest(url: url)
        if let referer { request.setValue(referer, forHTTPHeaderField: "Referer") }
        request.setValue("application/json, text/plain, */*", forHTTPHeaderField: "Accept")
        let (data, response) = try await session.data(for: request)
        if let http = response as? HTTPURLResponse {
            absorb(cookiesFrom: http, url: url)
        }
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw BiliError.decode("非 JSON 响应：\(String(decoding: data.prefix(120), as: UTF8.self))")
        }
        let code = json["code"] as? Int ?? 0
        if code != 0 {
            throw BiliError.api(code: code, message: json["message"] as? String ?? "未知错误", path: path)
        }
        return json["data"] ?? json
    }

    private func urlEncode(_ value: String) -> String {
        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "!*'();:@&=+$,/?%#[]")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }
}

enum BiliEndpoints {
    static let api = "https://api.bilibili.com"
    static let passport = "https://passport.bilibili.com"
    static let musicRankPage = "https://www.bilibili.com/v/popular/rank/music"
}

// MARK: - Track 展示辅助

extension TimeInterval {
    /// `3:07` / `1:02:33`，未知时长返回 `--:--`。
    var trackTimecode: String {
        guard isFinite, self > 0 else { return "--:--" }
        let total = Int(self.rounded())
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let seconds = total % 60
        if hours > 0 {
            return String(format: "%d:%02d:%02d", hours, minutes, seconds)
        }
        return String(format: "%d:%02d", minutes, seconds)
    }
}

/// `1.2万` / `3.4亿`，与 Electron 端 `formatCount` 一致。
func formatPlayCount(_ value: Int) -> String {
    if value >= 100_000_000 {
        return String(format: "%.1f亿", Double(value) / 100_000_000)
    }
    if value >= 10_000 {
        return String(format: "%.1f万", Double(value) / 10_000)
    }
    return String(value)
}
