import Foundation

public struct WebDavError: Error, Equatable, CustomStringConvertible {
    public let code: Int
    /// Erreur qui ne se résoudra pas seule : inutile de réessayer.
    public var fatal: Bool { [401, 403, 507].contains(code) }

    public var description: String {
        let reason = switch code {
        case 401: "identifiants refusés : mot de passe d'application révoqué ou e-mail incorrect"
        case 403: "accès refusé (WebDAV réservé aux offres payantes ?)"
        case 404: "introuvable"
        case 409: "dossier parent manquant ou fichier à la place d'un dossier"
        case 411: "taille requise (Content-Length)"
        case 413: "fichier trop volumineux pour le serveur"
        case 423: "ressource verrouillée"
        case 507: "quota kDrive plein"
        case 500...599: "erreur serveur kDrive"
        default: "erreur HTTP \(code)"
        }
        return "WebDAV \(code) : \(reason)"
    }
}

public struct DavStat: Equatable, Sendable { public let size: Int?, isDir: Bool }

/// Client WebDAV minimal pour kDrive. PUT : Content-Length exact, jamais de chunked (kDrive refuse les
/// tailles inconnues), fichier lu en flux, `If-None-Match: *` pour ne jamais écraser.
public struct WebDavClient: Sendable {
    private let session: URLSession
    private let base: URL
    private let auth: String

    public init(session: URLSession, base: URL, user: String, password: String) {
        self.session = session; self.base = base
        auth = "Basic " + Data("\(user):\(password)".utf8).base64EncodedString()
    }

    func url(_ segments: [String], dir: Bool = false) -> URL {
        var u = base
        for s in segments where !s.isEmpty { u.append(path: s, directoryHint: .notDirectory) }
        return dir ? u.appending(path: "", directoryHint: .isDirectory) : u
    }

    private func request(_ method: String, _ u: URL) -> URLRequest {
        var r = URLRequest(url: u, timeoutInterval: 60)
        r.httpMethod = method
        r.setValue(auth, forHTTPHeaderField: "Authorization")
        return r
    }

    private func send(_ r: URLRequest) async throws -> (Int, Data) {
        let (data, resp) = try await session.data(for: r)
        return ((resp as? HTTPURLResponse)?.statusCode ?? 0, data)
    }

    private static let propfindBody = #"<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>"#

    public func propfind(_ segments: [String]) async throws -> DavStat? {
        var r = request("PROPFIND", url(segments))
        r.setValue("0", forHTTPHeaderField: "Depth")
        r.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        r.httpBody = Data(Self.propfindBody.utf8)
        let (code, data) = try await send(r)
        switch code {
        case 200, 207: return Self.parseStat(String(decoding: data, as: UTF8.self))
        case 404: return nil
        default: throw WebDavError(code: code)
        }
    }

    public func mkcol(_ segments: [String]) async throws {
        let (code, _) = try await send(request("MKCOL", url(segments, dir: true)))
        guard [200, 201, 204, 405].contains(code) else { throw WebDavError(code: code) }   // 405 : existe déjà
    }

    /// Crée chaque niveau manquant (MKCOL n'est pas récursif).
    public func ensureDirs(_ segments: [String]) async throws {
        for i in 1...max(segments.count, 1) where i <= segments.count {
            let s = Array(segments.prefix(i))
            guard let st = try await propfind(s) else { try await mkcol(s); continue }
            if !st.isDir { throw WebDavError(code: 409) }
        }
    }

    /// `true` si créé, `false` si la cible existe déjà (412 : rien n'a été écrasé).
    public func put(_ segments: [String], file: URL, size: Int, mime: String,
                    onProgress: @escaping @Sendable (Int64) -> Void = { _ in }) async throws -> Bool {
        guard let stream = InputStream(url: file) else { throw CocoaError(.fileReadNoSuchFile) }
        var r = request("PUT", url(segments))
        r.setValue(mime, forHTTPHeaderField: "Content-Type")
        r.setValue(String(size), forHTTPHeaderField: "Content-Length")
        r.setValue("*", forHTTPHeaderField: "If-None-Match")
        r.httpBodyStream = stream
        let (data, resp) = try await session.data(for: r, delegate: UploadProgress(onProgress))
        _ = data
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        switch code {
        case 200, 201, 204: return true
        case 412: return false
        default: throw WebDavError(code: code)
        }
    }

    /// Envoi sans jamais écraser, idempotent en reprise. `previousPath` : chemin persisté lors d'une
    /// tentative précédente ; `persist` est appelé AVANT chaque PUT avec le chemin choisi.
    public func uploadNoOverwrite(dir: [String], fileName: String, file: URL, size: Int, mime: String, previousPath: String?,
                                  persist: (String) async throws -> Void,
                                  onProgress: @escaping @Sendable (Int64) -> Void = { _ in }) async throws -> String {
        var attempt = 0
        while attempt <= 50 {
            let path = dir + [RemotePathPlanner.candidate(fileName, attempt: attempt)]
            let full = RemotePathPlanner.join(path)
            if let st = try await propfind(path) {
                if st.size == size && previousPath == full { return full }   // reprise : déjà envoyé par nous
                attempt += 1; continue
            }
            try await persist(full)
            if try await put(path, file: file, size: size, mime: mime, onProgress: onProgress) { return full }
            attempt += 1   // 412 : apparu entre-temps
        }
        throw WebDavError(code: 409)
    }

    private static let length = try! NSRegularExpression(pattern: #"<(?:[A-Za-z0-9]+:)?getcontentlength[^>]*>\s*(\d+)\s*<"#)
    private static let collection = try! NSRegularExpression(pattern: #"<(?:[A-Za-z0-9]+:)?collection\s*/?>"#)

    static func parseStat(_ xml: String) -> DavStat {
        let ns = xml as NSString, all = NSRange(location: 0, length: ns.length)
        let size = length.firstMatch(in: xml, range: all).flatMap { Int(ns.substring(with: $0.range(at: 1))) }
        return DavStat(size: size, isDir: collection.firstMatch(in: xml, range: all) != nil)
    }
}

private final class UploadProgress: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let onProgress: @Sendable (Int64) -> Void
    init(_ f: @escaping @Sendable (Int64) -> Void) { onProgress = f }
    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64,
                    totalBytesSent: Int64, totalBytesExpectedToSend: Int64) { onProgress(totalBytesSent) }
}
