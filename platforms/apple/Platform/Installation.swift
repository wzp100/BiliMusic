import Foundation
import Security

/// The legacy defaults and account remain untouched. Rust applies its migration
/// receipt transaction before publishing any library or player state.
extension Installation {
    static func open() throws -> Installation {
        let fs = FileManager.default
        #if DEBUG
        if let name = ProcessInfo.processInfo.environment["BILIMUSIC_UI_TEST"],
           let id = UUID(uuidString: name) {
            let dir = fs.temporaryDirectory.appendingPathComponent(id.uuidString, isDirectory: true)
            guard let fixtures = Bundle.main.url(forResource: "fixtures", withExtension: nil) else {
                throw CocoaError(.fileNoSuchFile)
            }
            if !fs.fileExists(atPath: dir.path) { try fs.copyItem(at: fixtures, to: dir) }
            return Installation(root: dir, vault: "",
                snapshot: try String(contentsOf: dir.appendingPathComponent("legacy.json"), encoding: .utf8),
                isolated: true, canPersist: false)
        }
        #endif
        let dir = try fs.url(for: .applicationSupportDirectory, in: .userDomainMask,
                             appropriateFor: nil, create: true).appendingPathComponent("BiliMusic", isDirectory: true)
        let defaults = UserDefaults.standard
        var data: [String: String] = [:]
        for suffix in ["recent", "favorites", "playlists", "playlists_deleted", "favorites_deleted",
                       "downloads_v1", "settings", "player_state"] {
            let key = "bilimusic_" + suffix
            if let bytes = defaults.data(forKey: key) { data[key] = String(decoding: bytes, as: UTF8.self) }
        }
        for key in ["bilimusic_device_id", "bilimusic_last_sync"] {
            if let text = defaults.string(forKey: key) { data[key] = text }
        }
        if let volume = defaults.object(forKey: "bilimusic_volume") as? Double {
            data["bilimusic_volume"] = String(volume)
        }
        if let muted = defaults.object(forKey: "bilimusic_muted") as? Bool {
            data["bilimusic_muted"] = String(muted)
        }
        #if os(macOS)
        if !data.isEmpty { data["bilimusic_origin"] = "macos" }
        #else
        if !data.isEmpty { data["bilimusic_origin"] = "ios" }
        #endif
        let snapshot = data.isEmpty ? "" : try document(data)
        do {
            let vault = try SecretStore.read() ?? previousAccount(defaults)
            return Installation(root: dir, vault: vault, snapshot: snapshot, isolated: false, canPersist: true)
        } catch {
            return Installation(root: dir, vault: "", snapshot: snapshot, isolated: false, canPersist: false)
        }
    }

    private static func previousAccount(_ defaults: UserDefaults) throws -> String {
        let site = URL(string: "https://www.bilibili.com/")!
        let cookies = HTTPCookieStorage.shared.cookies(for: site) ?? []
        let header = HTTPCookie.requestHeaderFields(with: cookies)["Cookie"] ?? ""
        var values = ["cookies": header]
        if let bytes = defaults.data(forKey: "bilimusic_webdav_config") {
            values["legacy_apple_config"] = String(decoding: bytes, as: UTF8.self)
            values["dav_password"] = try SecretStore.read(service: "com.hanversion.bilimusic.webdav", account: "password") ?? ""
        }
        return try document(values)
    }

    private static func document(_ values: [String: String]) throws -> String {
        String(decoding: try JSONSerialization.data(withJSONObject: values), as: UTF8.self)
    }
}

enum SecretStore {
    private static let serviceName = "com.hanversion.bilimusic.vault"
    private static func query(_ service: String, _ account: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
         kSecAttrAccount as String: account]
    }
    static func read(service: String = serviceName, account: String = "core") throws -> String? {
        var request = query(service, account)
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data, let value = String(data: data, encoding: .utf8)
        else { throw CocoaError(.fileReadNoPermission) }
        return value
    }
    static func save(_ value: String) throws {
        let key = query(serviceName, "core")
        let data: [String: Any] = [kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        var result = SecItemUpdate(key as CFDictionary, data as CFDictionary)
        if result == errSecItemNotFound {
            result = SecItemAdd(key.merging(data) { _, new in new } as CFDictionary, nil)
        }
        if result != errSecSuccess { throw CocoaError(.fileWriteNoPermission) }
    }
}

extension MusicClient {
    func start() async {
        await start(
            open: { try Installation.open() },
            persist: { try SecretStore.save($0) },
            makeAudio: { AudioEngine(send: $0) }
        )
    }
}
