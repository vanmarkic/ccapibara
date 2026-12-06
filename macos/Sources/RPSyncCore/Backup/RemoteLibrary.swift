import CryptoKit
import Foundation

/// Fichier sauvegardé sur kDrive, rangé par l'app dans `{racine}/EOS RP/{YYYY}/{YYYY-MM-DD}/`.
public struct RemotePhoto: Codable, Equatable, Sendable, Identifiable {
    public let path: String, name: String, day: String, size: Int?, modified: String?
    public var id: String { path }
    public var ext: String { PhotoKey.ext(name) }
    public var segments: [String] { path.split(separator: "/").map(String.init) }
    /// Numéro du boîtier (IMG_4739 → 4739) : ordre de prise de vue dans un même jour.
    var number: Int { Int(PhotoKey.baseName(name).reversed().prefix { $0.isNumber }.reversed().map(String.init).joined()) ?? 0 }
}

public struct RemoteListing: Codable, Equatable, Sendable {
    public let photos: [RemotePhoto]
    public let listedAt: Date
}

/// Photos présentes sur kDrive (Feature 4) : liste et images en cache disque, lecture seule (PROPFIND, GET).
public actor RemoteLibrary {
    public struct NotConfigured: Error {}

    private let cacheDir: URL
    private let target: @Sendable () async -> BackupTarget?

    public static var defaultCacheDir: URL { MediaCache.defaultBase.appendingPathComponent("kdrive") }

    public init(cacheDir: URL = RemoteLibrary.defaultCacheDir, target: @escaping @Sendable () async -> BackupTarget?) {
        self.cacheDir = cacheDir; self.target = target
    }

    private nonisolated var listingURL: URL { cacheDir.appendingPathComponent("listing.json") }

    public nonisolated func cachedListing() -> RemoteListing? {
        (try? Data(contentsOf: listingURL)).flatMap { try? JSONDecoder().decode(RemoteListing.self, from: $0) }
    }

    /// Parcourt années puis jours ; les dossiers et fichiers hors rangement sont ignorés.
    public func refresh() async throws -> RemoteListing {
        guard let t = await target() else { throw NotConfigured() }
        let base = RemotePathPlanner.base(root: t.root)
        var photos: [RemotePhoto] = []
        for year in try await t.dav.list(base) where year.isDir && year.name.count == 4 && year.name.allSatisfy(\.isNumber) {
            for day in try await t.dav.list(base + [year.name]) where day.isDir && PhotoKey.dayKey(day.name) == day.name {
                // photos et vidéos seulement : ni `.xmp` (LightCraft), ni fichiers cachés
                for f in try await t.dav.list(base + [year.name, day.name])
                where !f.isDir && !f.name.hasPrefix(".") && MediaTypes.kind(PhotoKey.ext(f.name)) != .other {
                    photos.append(RemotePhoto(path: RemotePathPlanner.join(base + [year.name, day.name, f.name]), name: f.name,
                                              day: day.name, size: f.size, modified: f.modified))
                }
            }
        }
        photos.sort { ($0.day, $0.number, $0.name) > ($1.day, $1.number, $1.name) }
        let listing = RemoteListing(photos: photos, listedAt: Date())
        try FileManager.default.createDirectory(at: cacheDir, withIntermediateDirectories: true)
        try JSONEncoder().encode(listing).write(to: listingURL, options: .atomic)
        return listing
    }

    private nonisolated func file(_ kind: String, _ p: RemotePhoto) -> URL {
        let h = SHA256.hash(data: Data(p.path.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
        return cacheDir.appendingPathComponent(kind).appendingPathComponent(h + "." + p.ext.lowercased())
    }

    private nonisolated func store(_ d: Data, _ u: URL) throws {
        try FileManager.default.createDirectory(at: u.deletingLastPathComponent(), withIntermediateDirectories: true)
        try d.write(to: u, options: .atomic)
    }

    public nonisolated func cachedThumbnail(_ p: RemotePhoto) -> Data? { try? Data(contentsOf: file("thumb", p)) }
    public nonisolated func cachedFull(_ p: RemotePhoto) -> Data? { try? Data(contentsOf: file("full", p)) }

    /// Vignette EXIF lue dans les 64 premiers Ko (JPG seulement) ; nil : afficher une icône.
    public func thumbnail(_ p: RemotePhoto) async throws -> Data? {
        if let d = cachedThumbnail(p) { return d }
        guard MediaTypes.kind(p.ext) == .jpeg, let t = await target() else { return nil }
        guard let thumb = EmbeddedThumbnail.jpeg(in: try await t.dav.get(p.segments, range: 0..<65_536)) else { return nil }
        try store(thumb, file("thumb", p))
        return thumb
    }

    /// Libellé d'une version (`ImageDescription` RP Sync), lu dans les 64 premiers Ko puis gardé en cache ; nil si absent.
    public func label(_ p: RemotePhoto) async -> String? {
        let u = file("label", p)
        if let cached = try? String(contentsOf: u, encoding: .utf8) { return cached.isEmpty ? RemoteEdits.defaultLabel(p.name) : cached }
        var head = cachedFull(p)
        if head == nil, let t = await target() { head = try? await t.dav.get(p.segments, range: 0..<65_536) }
        guard let head else { return RemoteEdits.defaultLabel(p.name) }   // hors connexion : on réessaiera
        let l = EditLabel.parse(EditLabel.description(inPrefix: head))
        try? store(Data((l ?? "").utf8), u)
        return l ?? RemoteEdits.defaultLabel(p.name)
    }

    /// Fichier complet pour le plein écran, téléchargé une seule fois.
    public func full(_ p: RemotePhoto) async throws -> Data {
        if let d = cachedFull(p) { return d }
        guard let t = await target() else { throw NotConfigured() }
        let d = try await t.dav.get(p.segments)
        try store(d, file("full", p))
        return d
    }
}

/// Un jour de la vue kDrive (même présentation que la galerie).
public struct RemoteSection: Identifiable, Sendable {
    public let id: String, title: String, subtitle: String
    public let photos: [RemotePhoto]
    /// Retouches `_auto` par chemin d'original (Feature 5).
    public let edits: [String: [RemotePhoto]]

    public func edits(for p: RemotePhoto) -> [RemotePhoto] { edits[p.path] ?? [] }

    /// `photos` déjà triées par `RemoteLibrary.refresh` (plus récentes d'abord).
    public static func build(_ all: [RemotePhoto], today: Date = Date()) -> [RemoteSection] {
        let (photos, edits) = RemoteEdits.group(all)
        var order: [String] = [], groups: [String: [RemotePhoto]] = [:]
        for p in photos {
            if groups[p.day] == nil { order.append(p.day) }
            groups[p.day, default: []].append(p)
        }
        return order.map { day in
            let ps = groups[day]!
            let videos = ps.filter { MediaTypes.kind($0.ext) == .video }.count, stills = ps.count - videos
            let sub = [stills > 0 ? Words.count(stills) : nil, videos > 0 ? Words.count(videos, "vidéo") : nil].compactMap { $0 }
            return RemoteSection(id: day, title: Words.day(day, today: today), subtitle: sub.joined(separator: " · "), photos: ps,
                                  edits: edits.filter { k, _ in ps.contains { $0.path == k } })
        }
    }
}
