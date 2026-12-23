import CoreBridge
import Foundation
import Security

/// The YouTube session lives in the Keychain only, and reaches Rust in memory.
enum SessionStore {
    private static let service = "local.humset.app"
    private static let account = "youtube-music-session"

    private struct Stored: Codable {
        var cookie: String
        var authUser: UInt32
    }

    static func load() -> Session? {
        let q: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess,
              let data = out as? Data,
              let s = try? JSONDecoder().decode(Stored.self, from: data)
        else { return nil }
        return Session(cookie: s.cookie, authUser: s.authUser)
    }

    static func save(_ s: Session) {
        clear()
        guard let data = try? JSONEncoder().encode(Stored(cookie: s.cookie, authUser: s.authUser)) else { return }
        let q: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
            kSecValueData as String: data,
        ]
        SecItemAdd(q as CFDictionary, nil)
    }

    static func clear() {
        let q: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(q as CFDictionary)
    }
}
