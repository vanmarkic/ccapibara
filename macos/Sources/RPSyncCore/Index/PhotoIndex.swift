import Foundation

public struct IndexError: Error, CustomStringConvertible { public let description: String }

/// Index SQLite des photos (libsqlite3 système). Accès sérialisés par un verrou, utilisable de partout.
public final class PhotoIndex: @unchecked Sendable {
    private let db: SQLiteDB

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
        try db.run("CREATE TABLE IF NOT EXISTS dirs (path TEXT PRIMARY KEY, fileCount INTEGER NOT NULL, signature TEXT NOT NULL, listedAt REAL NOT NULL)")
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
