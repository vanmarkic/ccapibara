import Foundation

/// Ligne de l'index local : un fichier de la carte et son avancement (même modèle que Android).
public struct PhotoRecord: Equatable, Sendable {
    /// Clé d'unicité (`PhotoKey`) : provisoire « p: » tant que taille/date inconnues.
    public var uid: String
    public var cardPath: String
    public var name: String
    public var ext: String
    public var dir: String
    public var size: Int?
    public var captureDate: String?
    public var dayKey: String?
    /// Tri : date de prise de vue triable, sinon « ~ », puis chemin.
    public var sortKey: String
    public var state: PhotoState = .discovered
    public var attempts = 0
    public var lastError: String?
    public var failedFrom: PhotoState?
    public var onCard = true
    public var localPath: String?
    public var localSize: Int?
    public var downloadedAt: Date?
    /// Chemin kDrive tenté/obtenu, persisté AVANT le PUT pour une reprise idempotente.
    public var remotePath: String?
    public var verifiedAt: Date?
    public var thumbCached = false
    public var previewCached = false
    public var discoveredAt: Date
    public var updatedAt: Date

    public init(uid: String, cardPath: String, name: String, ext: String, dir: String, size: Int? = nil,
                captureDate: String? = nil, dayKey: String? = nil, sortKey: String, discoveredAt: Date, updatedAt: Date) {
        self.uid = uid; self.cardPath = cardPath; self.name = name; self.ext = ext; self.dir = dir
        self.size = size; self.captureDate = captureDate; self.dayKey = dayKey; self.sortKey = sortKey
        self.discoveredAt = discoveredAt; self.updatedAt = updatedAt
    }

    /// Fichier vu sur la carte : clé définitive si taille et date sont connues, sinon provisoire.
    public static func fromCard(path: String, size: Int?, captureDate: String?, now: Date = Date()) -> PhotoRecord {
        let uid = if let size, let captureDate { PhotoKey.final(path, size: size, date: captureDate) } else { PhotoKey.provisional(path) }
        let dir = path.lastIndex(of: "/").map { String(path[..<$0]) } ?? ""
        return PhotoRecord(uid: uid, cardPath: path, name: PhotoKey.fileName(path), ext: PhotoKey.ext(path), dir: dir,
                           size: size, captureDate: captureDate, dayKey: PhotoKey.dayKey(captureDate),
                           sortKey: (PhotoKey.sortableDate(captureDate) ?? "~") + "|" + path,
                           discoveredAt: now, updatedAt: now)
    }

    /// Vue machine à états, pour appliquer `PhotoStateMachine.next` et réécrire le résultat.
    public var snapshot: StateSnapshot {
        get { StateSnapshot(state: state, attempts: attempts, lastError: lastError, failedFrom: failedFrom) }
        set { state = newValue.state; attempts = newValue.attempts; lastError = newValue.lastError; failedFrom = newValue.failedFrom }
    }
}

/// Dernier listage d'un dossier de la carte (détection d'une carte réinitialisée).
public struct DirRecord: Equatable, Sendable {
    public var path: String
    public var fileCount: Int
    public var signature: String
    public var listedAt: Date

    public init(path: String, fileCount: Int, signature: String, listedAt: Date) {
        self.path = path; self.fileCount = fileCount; self.signature = signature; self.listedAt = listedAt
    }
}
