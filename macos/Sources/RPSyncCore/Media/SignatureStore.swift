import Foundation

/// Signature partagée Android ↔ macOS sur kDrive : `{racine}/EOS RP/.rpsync/signature.json` (format v1).
/// Écriture conditionnelle (`If-Match` ETag, ou `If-None-Match: *` à la création) : sur un 412, relire, réappliquer la
/// modification, réessayer une fois. Dernière signature connue gardée en cache pour le hors-ligne.
/// Un fichier d'une version inconnue n'est jamais écrasé.
public actor SignatureStore {
    public struct Refused: Error, CustomStringConvertible { public let description: String }

    private let target: @Sendable () async -> BackupTarget?
    private nonisolated(unsafe) let cache: KeyValueStore

    public init(target: @escaping @Sendable () async -> BackupTarget?, cache: KeyValueStore) { self.target = target; self.cache = cache }

    public static func segments(root: String) -> [String] { RemotePathPlanner.base(root: root) + [".rpsync", "signature.json"] }

    private var cached: Signature { SignatureCodec.decode(cache.string(forKey: "signature.json")) ?? Signature() }

    private enum Remote { case missing, found(Signature, String?), unreadable }

    private func fetch(_ t: BackupTarget) async throws -> Remote {
        guard let (d, tag) = try await t.dav.getWithTag(Self.segments(root: t.root)) else { return .missing }
        let text = String(decoding: d, as: UTF8.self)
        guard let s = SignatureCodec.decode(text) else { return .unreadable }
        cache.set(text, forKey: "signature.json")
        return .found(s, tag)
    }

    /// Signature sur kDrive si joignable, sinon la dernière connue, sinon les réglages par défaut.
    public func load() async -> Signature {
        guard let t = await target(), let r = try? await fetch(t) else { return cached }
        switch r {
        case .missing: return cached
        case .found(let s, _): return s
        case .unreadable: return cached
        }
    }

    /// Applique `change` à la signature la plus récente et l'écrit ; renvoie la signature enregistrée.
    public func update(_ change: @Sendable (Signature) -> Signature) async throws -> Signature {
        guard let t = await target() else { throw Refused(description: "kDrive injoignable : signature non enregistrée") }
        let seg = Self.segments(root: t.root)
        for _ in 0..<2 {
            let current: Signature, tag: String?
            switch try await fetch(t) {
            case .missing: current = cached; tag = nil
            case .found(let s, let e): current = s; tag = e
            case .unreadable: throw Refused(description: "signature enregistrée dans un format plus récent : mettez l'app à jour")
            }
            let next = change(current), text = SignatureCodec.encode(next)
            try await t.dav.ensureDirs(Array(seg.dropLast()))
            if try await t.dav.putData(seg, Data(text.utf8), mime: "application/json", ifMatch: tag) {
                cache.set(text, forKey: "signature.json")
                return next
            }
        }
        throw Refused(description: "signature modifiée ailleurs en même temps : réessayez")
    }
}
