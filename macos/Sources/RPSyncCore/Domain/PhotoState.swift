/// Machine à états d'un fichier, identique à l'app Android.
/// DISCOVERED → DOWNLOADING → DOWNLOADED → UPLOADING → UPLOADED → VERIFIED, + FAILED.
/// FAILED mémorise l'étape stable d'où l'échec est parti, pour reprendre au bon endroit.
public enum PhotoState: String, Codable, Sendable, CaseIterable {
    case discovered, downloading, downloaded, uploading, uploaded, verified, failed
}

public enum BackupMode: String, Codable, Sendable { case manual, webdav }

public struct StateSnapshot: Equatable, Sendable {
    public var state: PhotoState
    public var attempts = 0
    public var lastError: String?
    public var failedFrom: PhotoState?

    public init(state: PhotoState, attempts: Int = 0, lastError: String? = nil, failedFrom: PhotoState? = nil) {
        self.state = state; self.attempts = attempts; self.lastError = lastError; self.failedFrom = failedFrom
    }
}

public enum StateEvent: Equatable, Sendable {
    case startDownload, downloadOk, startUpload, uploadOk, verified
    /// Vérification distante négative : on repart de DOWNLOADED.
    case verifyMismatch
    /// Déjà sur kDrive (même chemin, même taille, vérifié par PROPFIND) : sauvegardée sans copie (macOS, option A).
    case alreadyRemote
    case failure(String)
    case retry
    /// App quittée pendant un état transitoire : retour à l'état stable précédent.
    case interrupted
}

public struct IllegalTransition: Error, CustomStringConvertible {
    public let description: String
}

public enum PhotoStateMachine {
    public static func next(_ s: StateSnapshot, _ e: StateEvent) throws -> StateSnapshot {
        var n = s
        switch e {
        case .startDownload: try s.require(.discovered); n.state = .downloading
        case .downloadOk: try s.require(.downloading); n.state = .downloaded; n.lastError = nil
        case .startUpload: try s.require(.downloaded); n.state = .uploading
        case .uploadOk: try s.require(.uploading); n.state = .uploaded; n.lastError = nil
        case .verified: try s.require(.uploaded, .downloaded); n.state = .verified; n.lastError = nil
        case .verifyMismatch: try s.require(.uploaded); n.state = .downloaded
        case .alreadyRemote: try s.require(.discovered, .downloaded); n.state = .verified; n.lastError = nil
        case .failure(let error):
            if s.state == .failed || s.state == .verified { throw IllegalTransition(description: "échec depuis \(s.state)") }
            n = StateSnapshot(state: .failed, attempts: s.attempts + 1, lastError: error, failedFrom: stableBefore(s.state))
        case .retry: try s.require(.failed); n.state = s.failedFrom ?? .discovered
        case .interrupted: n.state = stableBefore(s.state)
        }
        return n
    }

    public static func stableBefore(_ st: PhotoState) -> PhotoState {
        switch st {
        case .downloading: .discovered
        case .uploading: .downloaded
        default: st
        }
    }
}

private extension StateSnapshot {
    func require(_ allowed: PhotoState...) throws {
        guard allowed.contains(state) else {
            throw IllegalTransition(description: "\(state) → attendu \(allowed.map(\.rawValue).joined(separator: ", "))")
        }
    }
}
