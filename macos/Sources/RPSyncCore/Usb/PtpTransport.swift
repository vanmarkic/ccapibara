import Foundation

/// Fichier vu en USB : chemin normalisé (« sd/100CANON/IMG_4739.JPG »), taille 64 bits,
/// `ModificationDate` PTP « YYYYMMDDThhmmss » telle qu'écrite par le boîtier (contrat de clé v3).
public struct PtpFile: Sendable, Equatable {
    public let path: String, size: Int, modified: String
    public init(path: String, size: Int, modified: String) { self.path = path; self.size = size; self.modified = modified }
}

/// Ce dont le transport USB a besoin de l'appareil (ImageCaptureCore dans l'app, faux appareil en test).
public protocol PtpCamera: Sendable {
    var model: String { get }
    func catalog() async throws -> [PtpFile]
    func thumbnail(_ path: String) async throws -> Data
    func read(_ path: String, offset: Int64, length: Int64) async throws -> Data
}

/// Transport USB-C : même contrat que le Wi-Fi (chemins normalisés). Aperçu = vignette PTP agrandie
/// (décision 2026-12-06) ; copie par blocs avec reprise depuis la taille du `.part`. Lecture seule.
public final class PtpTransport: CameraTransport, @unchecked Sendable {
    private let camera: PtpCamera
    private let scheduler: CameraRequestScheduler
    private let chunk: Int64

    public init(camera: PtpCamera, scheduler: CameraRequestScheduler, chunk: Int64 = 4 * 1024 * 1024) {
        self.camera = camera; self.scheduler = scheduler; self.chunk = chunk
    }

    private func files() async throws -> [PtpFile] { try await camera.catalog() }

    public func ping() async -> Bool { (try? await files()) != nil }

    public func discover() async throws -> Capabilities {
        _ = try await files()
        return Capabilities(paths: [], contentsRoots: [""], pollingPath: nil, model: camera.model)
    }

    public func count(_ dir: String, priority: Priority) async throws -> Int? { try await listDir(dir, priority: priority).files.count }

    public func listDir(_ dir: String, priority: Priority) async throws -> DirListing {
        let prefix = dir.isEmpty ? "" : dir + "/"
        var subdirs: [String] = [], files: [String] = []
        for f in try await self.files() where f.path.hasPrefix(prefix) {
            let rest = f.path.dropFirst(prefix.count)
            if let slash = rest.firstIndex(of: "/") {
                let sub = prefix + rest[..<slash]
                if !subdirs.contains(sub) { subdirs.append(sub) }
            } else {
                files.append(f.path)
            }
        }
        return DirListing(subdirs: subdirs.sorted(), files: files.sorted(), count: files.count)
    }

    public func info(_ path: String, priority: Priority) async throws -> FileInfo? {
        guard let f = try await files().first(where: { $0.path == path }) else { return nil }
        return FileInfo(size: f.size, date: f.modified, playtime: nil)
    }

    public func variant(_ path: String, _ v: Variant, priority: Priority) async throws -> Data {
        let cam = camera
        return try await scheduler.run(priority, .small, bytes: { Int64($0.count) }) { try await cam.thumbnail(path) }
    }

    public func displayOrFallback(_ path: String, priority: Priority) async throws -> Data {
        try await variant(path, .thumbnail, priority: priority)
    }

    public func download(_ path: String, to part: URL, priority: Priority,
                         onProgress: @escaping @Sendable (Int64, Int64?) -> Void) async throws -> DownloadResult {
        guard let f = try await files().first(where: { $0.path == path }) else { throw CameraError.http(404) }
        let (cam, chunk, size) = (camera, chunk, Int64(f.size))
        return try await scheduler.run(priority, .large, bytes: { $0.written }) {
            let fm = FileManager.default
            if !fm.fileExists(atPath: part.path) { fm.createFile(atPath: part.path, contents: nil) }
            var have = ((try? fm.attributesOfItem(atPath: part.path))?[.size] as? NSNumber)?.int64Value ?? 0
            let handle = try FileHandle(forWritingTo: part)
            defer { try? handle.close() }
            if have > size { try handle.truncate(atOffset: 0); have = 0 }   // .part étranger : on repart de zéro
            let resumed = have > 0
            try handle.seekToEnd()
            var offset = have
            while offset < size {
                try Task.checkCancellation()
                let d = try await cam.read(path, offset: offset, length: min(chunk, size - offset))
                guard !d.isEmpty else { break }
                try handle.write(contentsOf: d)
                offset += Int64(d.count)
                onProgress(offset, size)
            }
            return DownloadResult(written: offset, expected: size, resumed: resumed)
        }
    }
}
