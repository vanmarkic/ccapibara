import Foundation
import Security

/// Réglages non secrets (UserDefaults). Le mot de passe kDrive passe par `SecretStore`.
public struct AppSettings: Equatable, Sendable {
    public var cameraAddress = CameraTarget.defaultAddress
    public var mode = BackupMode.manual
    public var kdriveId = ""
    public var kdriveEmail = ""
    public var remoteRoot = "/Photos"

    public init() {}

    public var webDavURL: URL? {
        let id = kdriveId.trimmingCharacters(in: .whitespaces)
        return id.isEmpty ? nil : URL(string: "https://\(id).connect.kdrive.infomaniak.com")
    }

    /// Dossier kDrive où iront les photos d'un jour (même rangement que l'app Android).
    public func remotePreview(day: String) -> String {
        RemotePathPlanner.join(RemotePathPlanner.dir(root: remoteRoot, day: day)) + "/"
    }

    /// Avertissements non bloquants.
    public var hints: [String] {
        let last = remoteRoot.split(separator: "/").last.map(String.init)
        return last == "EOS RP"
            ? ["« EOS RP » est ajouté automatiquement : indiquez « /Photos » pour ranger les photos dans /Photos/EOS RP/…"] : []
    }

    /// Ce qui empêche d'utiliser ces réglages, en phrases lisibles ; vide si tout va bien.
    public func problems(hasPassword: Bool) -> [String] {
        var out: [String] = []
        if !cameraAddress.trimmingCharacters(in: .whitespaces).isEmpty, CameraTarget(address: cameraAddress) == nil {
            out.append("L'adresse de l'appareil photo n'est pas valide (exemple : 192.168.1.10:8080), ou laissez vide pour la recherche automatique.")
        }
        guard mode == .webdav else { return out }
        let id = kdriveId.trimmingCharacters(in: .whitespaces), email = kdriveEmail.trimmingCharacters(in: .whitespaces)
        if id.isEmpty {
            out.append("Indiquez l'identifiant de votre kDrive (les chiffres dans l'adresse kdrive.infomaniak.com/app/drive/…).")
        } else if !id.allSatisfy(\.isNumber) {
            out.append("L'identifiant kDrive ne contient que des chiffres.")
        }
        if email.isEmpty {
            out.append("Indiquez l'adresse e-mail de votre compte Infomaniak.")
        } else if email.firstMatch(of: #/^[^@\s]+@[^@\s]+\.[^@\s]+$/#) == nil {
            out.append("L'adresse e-mail n'est pas valide.")
        }
        if !hasPassword { out.append("Indiquez un mot de passe d'application kDrive.") }
        return out
    }
}

/// Stockage clé-valeur des réglages : UserDefaults dans l'app, mémoire dans les tests.
public protocol KeyValueStore: AnyObject {
    func string(forKey: String) -> String?
    func set(_ value: Any?, forKey: String)
}

extension UserDefaults: KeyValueStore {}

public final class MemoryStore: KeyValueStore {
    private var values: [String: String] = [:]
    public init() {}
    public func string(forKey k: String) -> String? { values[k] }
    public func set(_ value: Any?, forKey k: String) { values[k] = value as? String }
}

public struct SettingsStore: @unchecked Sendable {
    private let defaults: KeyValueStore
    public init(defaults: KeyValueStore = UserDefaults.standard) { self.defaults = defaults }

    private enum K { static let address = "cameraAddress", mode = "backupMode", id = "kdriveId", email = "kdriveEmail", root = "remoteRoot" }

    public func load() -> AppSettings {
        var s = AppSettings()
        if let v = defaults.string(forKey: K.address) { s.cameraAddress = v }
        if let v = defaults.string(forKey: K.mode).flatMap(BackupMode.init) { s.mode = v }
        if let v = defaults.string(forKey: K.id) { s.kdriveId = v }
        if let v = defaults.string(forKey: K.email) { s.kdriveEmail = v }
        if let v = defaults.string(forKey: K.root) { s.remoteRoot = v }
        return s
    }

    public func save(_ s: AppSettings) {
        let t = { (x: String) in x.trimmingCharacters(in: .whitespaces) }
        defaults.set(t(s.cameraAddress), forKey: K.address)
        defaults.set(s.mode.rawValue, forKey: K.mode)
        defaults.set(t(s.kdriveId), forKey: K.id)
        defaults.set(t(s.kdriveEmail), forKey: K.email)
        defaults.set(t(s.remoteRoot), forKey: K.root)
    }
}

public enum SecretKey: String, Sendable { case kdrivePassword = "kdrive-app-password" }

/// Secrets : jamais dans un fichier ni un log.
public protocol SecretStore: Sendable {
    func get(_ key: SecretKey) throws -> String?
    func set(_ value: String?, for key: SecretKey) throws
}

public extension SecretStore {
    func has(_ key: SecretKey) -> Bool { ((try? get(key)) ?? nil)?.isEmpty == false }
}

public struct KeychainError: Error, CustomStringConvertible {
    public let status: OSStatus
    public var description: String { "Trousseau : \(SecCopyErrorMessageString(status, nil) as String? ?? "erreur \(status)")" }
}

/// Mots de passe génériques du trousseau de session, au nom de l'app.
public struct KeychainStore: SecretStore {
    public let service: String
    public init(service: String = "com.ccapibara.rpsync.mac") { self.service = service }

    private func query(_ key: SecretKey) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: key.rawValue]
    }

    public func get(_ key: SecretKey) throws -> String? {
        var q = query(key)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        let st = SecItemCopyMatching(q as CFDictionary, &out)
        if st == errSecItemNotFound { return nil }
        guard st == errSecSuccess, let d = out as? Data else { throw KeychainError(status: st) }
        return String(data: d, encoding: .utf8)
    }

    public func set(_ value: String?, for key: SecretKey) throws {
        guard let value, !value.isEmpty else {
            let st = SecItemDelete(query(key) as CFDictionary)
            guard st == errSecSuccess || st == errSecItemNotFound else { throw KeychainError(status: st) }
            return
        }
        let data = Data(value.utf8)
        var st = SecItemUpdate(query(key) as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if st == errSecItemNotFound {
            var add = query(key)
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
            st = SecItemAdd(add as CFDictionary, nil)
        }
        guard st == errSecSuccess else { throw KeychainError(status: st) }
    }
}
