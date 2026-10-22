import Foundation
import Security

struct WebDAVConfig: Codable, Equatable, Sendable {
    var url: String = ""
    var username: String = ""
    var password: String = ""

    var isConfigured: Bool {
        !url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !username.isEmpty
            && !password.isEmpty
    }

    private enum CodingKeys: String, CodingKey {
        case url, username
    }

    init(url: String = "", username: String = "", password: String = "") {
        self.url = url
        self.username = username
        self.password = password
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        url = try c.decodeIfPresent(String.self, forKey: .url) ?? ""
        username = try c.decodeIfPresent(String.self, forKey: .username) ?? ""
        // 密码只保存在钥匙串，偏好文件绝不编码明文。
        password = ""
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(url, forKey: .url)
        try c.encode(username, forKey: .username)
    }
}

/// WebDAV 密码存储。使用系统 Keychain，而不是 UserDefaults。
enum WebDAVCredentialStore {
    private static let service = "com.hanversion.bilimusic.webdav"
    private static let account = "password"

    static func read() -> String? {
        var query = baseQuery
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne

        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess,
              let data = result as? Data,
              let password = String(data: data, encoding: .utf8) else {
            return nil
        }
        return password
    }

    @discardableResult
    static func save(_ password: String) -> Bool {
        guard !password.isEmpty else {
            delete()
            return true
        }
        let data = Data(password.utf8)
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlock,
        ]
        let updateStatus = SecItemUpdate(
            baseQuery as CFDictionary,
            attributes as CFDictionary
        )
        if updateStatus == errSecSuccess { return true }
        guard updateStatus == errSecItemNotFound else { return false }

        var query = baseQuery
        attributes.forEach { query[$0.key] = $0.value }
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    static func delete() {
        SecItemDelete(baseQuery as CFDictionary)
    }

    private static var baseQuery: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }
}

struct WebDAVResult: Sendable {
    var ok: Bool
    var status: Int
    var etag: String?
    var content: String?
    var message: String?
}

enum WebDAVError: LocalizedError {
    case notConfigured
    case invalidURL
    case authentication
    case http(Int)
    case transport(String)

    var errorDescription: String? {
        switch self {
        case .notConfigured: "请先配置 WebDAV"
        case .invalidURL: "WebDAV 地址无效，请填写包含 http:// 或 https:// 的地址"
        case .authentication: "认证失败：请检查账号、密码或应用密码"
        case .http(let code): "WebDAV 请求失败（HTTP \(code)）"
        case .transport(let message): "无法连接 WebDAV：\(message)"
        }
    }
}

/// 只负责 WebDAV 传输：Basic 认证、MKCOL、GET/PUT 与 ETag。
/// 资料库合并逻辑留在 `SyncController`，与 Electron 版保持同一协议。
struct WebDAVClient: Sendable {
    static let syncDirectory = "bilimusic"
    static let syncFile = "sync.json"

    let config: WebDAVConfig

    func testConnection() async -> String? {
        guard config.isConfigured else { return WebDAVError.notConfigured.localizedDescription }
        guard let url = normalizedBaseURL else { return WebDAVError.invalidURL.localizedDescription }
        do {
            let result = try await request(url, method: "PROPFIND", body: nil)
            if result.status == 401 { return WebDAVError.authentication.localizedDescription }
            if result.status >= 200 && result.status < 400 { return nil }
            return WebDAVError.http(result.status).localizedDescription
        } catch {
            return (error as? LocalizedError)?.errorDescription ?? error.localizedDescription
        }
    }

    func getSyncFile() async throws -> WebDAVResult {
        guard let url = fileURL else { throw WebDAVError.invalidURL }
        return try await request(url, method: "GET", body: nil)
    }

    func putSyncFile(_ content: String, etag: String?) async throws -> WebDAVResult {
        guard let directory = directoryURL else { throw WebDAVError.invalidURL }
        _ = try? await request(directory, method: "MKCOL", body: nil)
        guard let url = fileURL else { throw WebDAVError.invalidURL }
        var headers = ["Content-Type": "application/json; charset=utf-8"]
        if let etag, !etag.isEmpty { headers["If-Match"] = etag }
        return try await request(url, method: "PUT", headers: headers, body: Data(content.utf8))
    }

    private var normalizedBaseURL: URL? {
        var value = config.url.trimmingCharacters(in: .whitespacesAndNewlines)
        if !value.contains("://") { value = "https://\(value)" }
        guard var components = URLComponents(string: value) else { return nil }
        components.path = components.path.replacingOccurrences(
            of: "/+$",
            with: "",
            options: .regularExpression
        )
        return components.url
    }

    private var directoryURL: URL? {
        normalizedBaseURL?
            .appendingPathComponent(Self.syncDirectory, isDirectory: true)
            .appendingPathComponent("", isDirectory: true)
    }

    private var fileURL: URL? {
        directoryURL?.appendingPathComponent(Self.syncFile)
    }

    private func request(
        _ url: URL,
        method: String,
        headers: [String: String] = [:],
        body: Data? = nil
    ) async throws -> WebDAVResult {
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.httpBody = body
        request.timeoutInterval = 30
        request.setValue(authorization, forHTTPHeaderField: "Authorization")
        request.setValue("BiliMusic/1.0", forHTTPHeaderField: "User-Agent")
        request.setValue("1", forHTTPHeaderField: "Depth")
        for (key, value) in headers {
            request.setValue(value, forHTTPHeaderField: key)
        }

        do {
            let (data, response) = try await URLSession.shared.data(for: request)
            guard let http = response as? HTTPURLResponse else {
                throw WebDAVError.transport("响应格式无效")
            }
            if http.statusCode == 401 { throw WebDAVError.authentication }
            let etag = http.value(forHTTPHeaderField: "ETag")
            let text = String(data: data, encoding: .utf8)
            return WebDAVResult(
                ok: (200..<300).contains(http.statusCode) || http.statusCode == 404,
                status: http.statusCode,
                etag: etag,
                content: text
            )
        } catch let error as WebDAVError {
            throw error
        } catch {
            throw WebDAVError.transport(error.localizedDescription)
        }
    }

    private var authorization: String {
        let raw = "\(config.username):\(config.password)"
        return "Basic \(Data(raw.utf8).base64EncodedString())"
    }
}
