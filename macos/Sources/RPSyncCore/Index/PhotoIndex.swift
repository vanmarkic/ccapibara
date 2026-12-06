import Foundation

public struct IndexError: Error, CustomStringConvertible { public let description: String }

/// Index SQLite des photos (libsqlite3 système). Accès sérialisés par un verrou, utilisable de partout.
public final class PhotoIndex: @unchecked Sendable {
    private let db: SQLiteDB
    /// Clés remplacées par la dernière migration (pour renommer le cache des vignettes).
    public private(set) var migratedKeys: [(old: String, new: String)] = []
    static let schemaVersion = 2

    private static let columns = ["uid", "cardPath", "name", "ext", "dir", "size", "captureDate", "dayKey", "sortKey",
                                  "state", "attempts", "lastError", "failedFrom", "onCard", "localPath", "localSize",
                                  "downloadedAt", "remotePath", "verifiedAt", "thumbCached", "previewCached",
                                  "discoveredAt", "updatedAt"]
    private static let insertSQL = "INTO photos (\(columns.joined(separator: ","))) VALUES (\(columns.map { _ in "?" }.joined(separator: ",")))"

    /// `path` : fichier de la base, ou « :memory: » pour les tests.
    public init(path: String) throws {
        db = try SQLiteDB(path: path)
        try db.run("PRAGMA journal_mode=WAL")
        try db.run("""
            CREATE TABLE IF NOT EXISTS photos (uid TEXT PRIMARY KEY, cardPath TEXT NOT NULL, name TEXT NOT NULL,
              ext TEXT NOT NULL, dir TEXT NOT NULL, size INTEGER, captureDate TEXT, dayKey TEXT, sortKey TEXT NOT NULL,
              state TEXT NOT NULL, attempts INTEGER NOT NULL, lastError TEXT, failedFrom TEXT, onCard INTEGER NOT NULL,
              localPath TEXT, localSize INTEGER, downloadedAt REAL, remotePath TEXT, verifiedAt REAL,
              thumbCached INTEGER NOT NULL, previewCached INTEGER NOT NULL, discoveredAt REAL NOT NULL, updatedAt REAL NOT NULL)
            """)
        for c in ["cardPath", "state", "dayKey", "sortKey", "dir"] { try db.run("CREATE INDEX IF NOT EXISTS photos_\(c) ON photos(\(c))") }
        // Feature 5 : écart de retouche par photo (clé de photo, ou « r: » + chemin kDrive) et mesures de scène.
        try db.run("CREATE TABLE IF NOT EXISTS tones (key TEXT PRIMARY KEY, ev REAL NOT NULL, contrast REAL NOT NULL, manual INTEGER NOT NULL, features TEXT, updatedAt REAL NOT NULL)")
        try db.run("CREATE TABLE IF NOT EXISTS dirs (path TEXT PRIMARY KEY, fileCount INTEGER NOT NULL, signature TEXT NOT NULL, listedAt REAL NOT NULL)")
        var version = 0
        try db.query("PRAGMA user_version", []) { version = int($0, 0) ?? 0 }
        for (v, step) in [(1, migrateKeys), (2, migratePaths)] where version < v {
            try db.locked { try db.run("BEGIN IMMEDIATE"); do { try step(); try db.run("COMMIT") } catch { try? db.run("ROLLBACK"); throw error } }
        }
        try setSchemaVersion(Self.schemaVersion)
    }

    // MARK: Retouches (Feature 5)

    public struct Tone: Equatable, Sendable { public let offset: Offset, manual: Bool, features: Features? }

    public func setTone(_ key: String, _ o: Offset, manual: Bool, features: Features?) throws {
        try db.run("INSERT OR REPLACE INTO tones (key, ev, contrast, manual, features, updatedAt) VALUES (?, ?, ?, ?, ?, ?)",
                   [key, o.ev, o.contrast, manual, features?.encode(), Date()])
    }

    public func tone(_ key: String) throws -> Tone? {
        var out: Tone?
        try db.query("SELECT ev, contrast, manual, features FROM tones WHERE key = ?", [key]) { s in
            out = Tone(offset: Offset(ev: double(s, 0), contrast: double(s, 1)),
                       manual: int(s, 2) == 1, features: Features.decode(text(s, 3)))
        }
        return out
    }

    /// Exemples d'apprentissage : photos ajustées à la main dont la scène a été mesurée.
    public func examples() throws -> [Example] {
        var out: [Example] = []
        try db.query("SELECT ev, contrast, features FROM tones WHERE manual = 1 AND features IS NOT NULL ORDER BY updatedAt", []) { s in
            if let f = Features.decode(text(s, 2)) {
                out.append(Example(features: f, offset: Offset(ev: double(s, 0), contrast: double(s, 1))))
            }
        }
        return out
    }

    /// Tendance adoptée dans la signature : chaque écart est recalé d'autant (rendu inchangé).
    public func shiftTones(by t: Offset) throws {
        try db.run("UPDATE tones SET ev = ev - ?, contrast = contrast - ?", [t.ev, t.contrast])
    }

    // MARK: Photos

    public func get(_ uid: String) throws -> PhotoRecord? { try photos("WHERE uid = ?", [uid]).first }
    public func all() throws -> [PhotoRecord] { try photos("ORDER BY sortKey DESC, cardPath DESC") }
    public func byDir(_ dir: String) throws -> [PhotoRecord] { try photos("WHERE dir = ?", [dir]) }
    public func inState(_ s: PhotoState) throws -> [PhotoRecord] { try photos("WHERE state = ? ORDER BY sortKey ASC", [s.rawValue]) }
    public func failed() throws -> [PhotoRecord] { try photos("WHERE state = 'failed' ORDER BY updatedAt DESC") }
    public func provisional(limit: Int) throws -> [PhotoRecord] {
        try photos("WHERE uid LIKE 'p:%' AND onCard = 1 ORDER BY sortKey DESC LIMIT ?", [limit])
    }

    public func counts() throws -> [PhotoState: Int] {
        var out: [PhotoState: Int] = [:]
        try db.query("SELECT state, COUNT(*) FROM photos GROUP BY state", []) { s in
            if let st = PhotoState(rawValue: text(s, 0)!) { out[st] = int(s, 1) }
        }
        return out
    }

    /// Insère si la clé est absente ; `false` si une ligne existait déjà (laissée intacte).
    @discardableResult
    public func insertIgnore(_ r: PhotoRecord) throws -> Bool {
        try db.locked { try db.run("INSERT OR IGNORE " + Self.insertSQL, Self.values(r)); return db.changes > 0 }
    }
    public func upsert(_ r: PhotoRecord) throws { try db.run("INSERT OR REPLACE " + Self.insertSQL, Self.values(r)) }
    public func delete(_ uid: String) throws { try db.run("DELETE FROM photos WHERE uid = ?", [uid]) }

    public func setOnCard(dir: String, _ onCard: Bool) throws { try db.run("UPDATE photos SET onCard = ? WHERE dir = ?", [onCard, dir]) }
    public func markThumb(_ uid: String) throws { try db.run("UPDATE photos SET thumbCached = 1 WHERE uid = ?", [uid]) }
    public func markPreview(_ uid: String) throws { try db.run("UPDATE photos SET previewCached = 1 WHERE uid = ?", [uid]) }

    /// Reprise après arrêt brutal : états transitoires → état stable précédent.
    public func resetTransient() throws {
        try db.run("UPDATE photos SET state = 'discovered' WHERE state = 'downloading'")
        try db.run("UPDATE photos SET state = 'downloaded' WHERE state = 'uploading'")
    }

    /// Remplace une ligne provisoire par sa clé définitive ; fusion si la clé définitive existe déjà.
    public func rekey(old: PhotoRecord, new: PhotoRecord) throws -> PhotoRecord {
        try db.locked {
            try db.run("BEGIN IMMEDIATE")
            do {
                var result = new
                if var existing = try get(new.uid) { existing.onCard = true; existing.cardPath = new.cardPath; result = existing }
                try delete(old.uid)
                try upsert(result)
                try db.run("COMMIT")
                return result
            } catch { try? db.run("ROLLBACK"); throw error }
        }
    }

    func setSchemaVersion(_ v: Int) throws { try db.run("PRAGMA user_version = \(v)") }

    /// v1 : clé indépendante du transport (chemin normalisé, date normalisée). Deux anciennes lignes pour
    /// la même photo fusionnent : l'état le plus avancé gagne, les champs manquants sont complétés.
    private func migrateKeys() throws {
        for r in try photos("") {
            let uid: String
            if PhotoKey.isProvisional(r.uid) { uid = PhotoKey.provisional(r.cardPath) }
            else if let size = r.size, let date = r.captureDate { uid = PhotoKey.final(r.cardPath, size: size, date: date) }
            else { continue }
            guard uid != r.uid else { continue }
            try delete(r.uid)
            var merged = r
            if let e = try get(uid) { merged = Self.merge(r, e) }
            merged.uid = uid
            try upsert(merged)
            migratedKeys.append((r.uid, uid))
        }
    }

    /// v2 : chemins normalisés (« sd/100CANON/IMG_1.JPG ») quel que soit le transport ; clés inchangées.
    private func migratePaths() throws {
        for var r in try photos("") {
            let n = PhotoKey.normalizedPath(r.cardPath)
            guard n != r.cardPath else { continue }
            r.cardPath = n
            r.dir = n.split(separator: "/").dropLast().joined(separator: "/")
            r.sortKey = (PhotoKey.sortableDate(r.captureDate) ?? "~") + "|" + n
            try upsert(r)
        }
        try db.run("DELETE FROM dirs")
    }

    private static func rank(_ s: PhotoState) -> Int {
        [.discovered: 0, .failed: 1, .downloading: 2, .downloaded: 3, .uploading: 4, .uploaded: 5, .verified: 6][s] ?? 0
    }

    static func merge(_ a: PhotoRecord, _ b: PhotoRecord) -> PhotoRecord {
        var w = rank(a.state) >= rank(b.state) ? a : b
        let l = rank(a.state) >= rank(b.state) ? b : a
        w.localPath = w.localPath ?? l.localPath; w.localSize = w.localSize ?? l.localSize
        w.downloadedAt = w.downloadedAt ?? l.downloadedAt; w.remotePath = w.remotePath ?? l.remotePath
        w.verifiedAt = w.verifiedAt ?? l.verifiedAt
        w.thumbCached = w.thumbCached || l.thumbCached; w.previewCached = w.previewCached || l.previewCached
        w.onCard = w.onCard || l.onCard
        return w
    }

    // MARK: Dossiers

    public func upsertDir(_ d: DirRecord) throws {
        try db.run("INSERT OR REPLACE INTO dirs (path, fileCount, signature, listedAt) VALUES (?, ?, ?, ?)",
                [d.path, d.fileCount, d.signature, d.listedAt])
    }

    public func dir(_ path: String) throws -> DirRecord? {
        var out: DirRecord?
        try db.query("SELECT path, fileCount, signature, listedAt FROM dirs WHERE path = ?", [path]) { s in
            out = DirRecord(path: text(s, 0)!, fileCount: int(s, 1)!, signature: text(s, 2)!,
                            listedAt: date(s, 3)!)
        }
        return out
    }
}

// MARK: Lignes ↔ PhotoRecord

private extension PhotoIndex {
    static func values(_ r: PhotoRecord) -> [Any?] {
        [r.uid, r.cardPath, r.name, r.ext, r.dir, r.size, r.captureDate, r.dayKey, r.sortKey, r.state.rawValue, r.attempts,
         r.lastError, r.failedFrom?.rawValue, r.onCard, r.localPath, r.localSize, r.downloadedAt, r.remotePath, r.verifiedAt,
         r.thumbCached, r.previewCached, r.discoveredAt, r.updatedAt]
    }

    func photos(_ clause: String, _ args: [Any?] = []) throws -> [PhotoRecord] {
        var out: [PhotoRecord] = []
        try db.query("SELECT \(Self.columns.joined(separator: ",")) FROM photos \(clause)", args) { s in
            var r = PhotoRecord(uid: text(s, 0)!, cardPath: text(s, 1)!, name: text(s, 2)!, ext: text(s, 3)!, dir: text(s, 4)!,
                                size: int(s, 5), captureDate: text(s, 6), dayKey: text(s, 7), sortKey: text(s, 8)!,
                                discoveredAt: date(s, 21)!, updatedAt: date(s, 22)!)
            r.state = PhotoState(rawValue: text(s, 9)!) ?? .discovered
            r.attempts = int(s, 10) ?? 0; r.lastError = text(s, 11); r.failedFrom = text(s, 12).flatMap(PhotoState.init)
            r.onCard = int(s, 13) == 1; r.localPath = text(s, 14); r.localSize = int(s, 15); r.downloadedAt = date(s, 16)
            r.remotePath = text(s, 17); r.verifiedAt = date(s, 18); r.thumbCached = int(s, 19) == 1; r.previewCached = int(s, 20) == 1
            out.append(r)
        }
        return out
    }
}
