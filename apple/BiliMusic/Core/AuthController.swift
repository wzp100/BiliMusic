import Foundation

/// 登录态与扫码流程。对应 Electron 端 `src/contexts/AuthContext.tsx`。
@MainActor
final class AuthController: ObservableObject {
    @Published private(set) var isLoggedIn = false
    @Published private(set) var username = "未登录"
    @Published private(set) var avatar = ""
    @Published private(set) var loading = true
    @Published var showLogin = false
    @Published var loginError: String?

    private static let cacheKey = "bilimusic_user"

    private struct CachedUser: Codable {
        var username: String
        var avatar: String
    }

    init() {
        if let data = UserDefaults.standard.data(forKey: Self.cacheKey),
           let cached = try? JSONDecoder().decode(CachedUser.self, from: data) {
            username = cached.username
            avatar = cached.avatar
        }
        Task { await refresh() }
    }

    func refresh() async {
        defer { loading = false }
        do {
            let user = try await BiliUserAPI.nav()
            if user.isLogin && user.mid > 0 {
                BiliSession.shared.apply(user: user)
                isLoggedIn = true
                username = user.uname.isEmpty ? "Bilibili 用户" : user.uname
                avatar = user.face
                let cached = CachedUser(username: username, avatar: avatar)
                if let data = try? JSONEncoder().encode(cached) {
                    UserDefaults.standard.set(data, forKey: Self.cacheKey)
                }
            } else {
                setLoggedOut()
            }
        } catch {
            setLoggedOut()
        }
    }

    func logout() {
        BiliSession.shared.clearLoginCookies()
        setLoggedOut()
    }

    private func setLoggedOut() {
        isLoggedIn = false
        username = "未登录"
        avatar = ""
        UserDefaults.standard.removeObject(forKey: Self.cacheKey)
        BiliSession.shared.apply(user: UserInfo())
    }
}

/// 扫码登录状态机：生成二维码 → 轮询 → 成功后刷新用户信息。
@MainActor
final class QRLoginController: ObservableObject {
    enum Phase: Equatable {
        case loading
        case waiting          // 未扫码
        case scanned          // 已扫码待确认
        case expired
        case succeeded
        case failed(String)
    }

    @Published private(set) var phase: Phase = .loading
    @Published private(set) var qrCodeURL = ""

    private var pollTask: Task<Void, Never>?
    var onSuccess: (() -> Void)?

    func start() {
        pollTask?.cancel()
        phase = .loading
        qrCodeURL = ""
        pollTask = Task { [weak self] in
            guard let self else { return }
            do {
                let code = try await BiliLoginAPI.generateQRCode()
                guard !Task.isCancelled else { return }
                self.qrCodeURL = code.url
                self.phase = .waiting
                await self.poll(key: code.key)
            } catch {
                self.phase = .failed((error as? LocalizedError)?.errorDescription ?? "二维码生成失败")
            }
        }
    }

    func cancel() {
        pollTask?.cancel()
        pollTask = nil
    }

    private func poll(key: String) async {
        var attempts = 0
        while !Task.isCancelled, attempts < 90 {
            attempts += 1
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            if Task.isCancelled { return }

            let status: BiliLoginAPI.PollStatus
            do {
                status = try await BiliLoginAPI.poll(key: key)
            } catch {
                continue // 网络抖动：继续轮询直到超时。
            }

            switch status {
            case .pending:
                if phase != .waiting { phase = .waiting }
            case .scanned:
                if phase != .scanned { phase = .scanned }
            case .confirmed:
                phase = .succeeded
                onSuccess?()
                return
            case .expired:
                phase = .expired
                return
            case .failed(let message):
                phase = .failed(message.isEmpty ? "登录失败" : message)
                return
            }
        }
        if !Task.isCancelled, phase != .succeeded { phase = .expired }
    }
}
