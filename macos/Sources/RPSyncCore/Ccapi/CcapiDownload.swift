import Foundation

/// `written` : taille du fichier après écriture ; `expected` : taille totale annoncée par le boîtier.
public struct DownloadResult: Sendable, Equatable {
    public let written: Int64, expected: Int64?, resumed: Bool
}

extension CcapiClient {
    /// Télécharge l'original dans `part`, en reprenant après les octets déjà présents (`Range`).
    /// 206 : reprise ; 200 : le boîtier a ignoré la reprise, le fichier repart de zéro.
    /// Classe large : un seul original à la fois (503 dès deux sur EOS RP).
    public func download(_ path: String, to part: URL, priority: Priority,
                         onProgress: @escaping @Sendable (Int64, Int64?) -> Void = { _, _ in }) async throws -> DownloadResult {
        let e = try ep()
        return try await scheduler.run(priority, .large, bytes: { $0.written }) {
            try await Self.stream(e, path, to: part, onProgress)
        }
    }

    private static func stream(_ e: CameraEndpoint, _ path: String, to part: URL,
                               _ onProgress: @Sendable (Int64, Int64?) -> Void) async throws -> DownloadResult {
        let fm = FileManager.default
        if !fm.fileExists(atPath: part.path) { fm.createFile(atPath: part.path, contents: nil) }
        let existing = ((try? fm.attributesOfItem(atPath: part.path))?[.size] as? NSNumber)?.int64Value ?? 0

        var req = URLRequest(url: url(e, path), timeoutInterval: 30)
        req.httpMethod = "GET"
        if existing > 0 { req.setValue("bytes=\(existing)-", forHTTPHeaderField: "Range") }
        let (bytes, resp) = try await e.session.bytes(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard code == 200 || code == 206 else { throw CameraError.http(code) }

        let resumed = code == 206 && existing > 0
        let handle = try FileHandle(forWritingTo: part)
        defer { try? handle.close() }
        var written: Int64 = 0
        if resumed { try handle.seekToEnd(); written = existing } else { try handle.truncate(atOffset: 0) }
        let length = resp.expectedContentLength >= 0 ? resp.expectedContentLength : nil
        let expected = length.map { resumed ? existing + $0 : $0 }

        let chunk = 256 * 1024
        var buffer = Data(capacity: chunk)
        var reported = written
        for try await b in bytes {
            buffer.append(b)
            guard buffer.count >= chunk else { continue }
            try handle.write(contentsOf: buffer); written += Int64(buffer.count); buffer.removeAll(keepingCapacity: true)
            if written - reported >= 512 * 1024 { onProgress(written, expected); reported = written }
        }
        if !buffer.isEmpty { try handle.write(contentsOf: buffer); written += Int64(buffer.count) }
        onProgress(written, expected)
        return DownloadResult(written: written, expected: expected, resumed: resumed)
    }
}
