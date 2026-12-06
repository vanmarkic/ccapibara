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

/// Élément d'un dossier distant (PROPFIND Depth 1).
public struct DavEntry: Equatable, Sendable, Codable {
    public let name: String, isDir: Bool, size: Int?, modified: String?
    public init(name: String, isDir: Bool, size: Int?, modified: String?) {
        self.name = name; self.isDir = isDir; self.size = size; self.modified = modified
    }
}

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

    /// Contenu direct d'un dossier ; dossier absent : liste vide.
    public func list(_ segments: [String]) async throws -> [DavEntry] {
        var r = request("PROPFIND", url(segments, dir: true))
        r.setValue("1", forHTTPHeaderField: "Depth")
        r.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        r.httpBody = Data(Self.listBody.utf8)
        let (code, data) = try await send(r)
        switch code {
        case 200, 207: return Self.parseListing(data, dirPath: url(segments).path(percentEncoded: false))
        case 404: return []
        default: throw WebDavError(code: code)
        }
    }

    /// GET du fichier, ou d'une plage d'octets (`Range`) — vignette lue au début du fichier.
    public func get(_ segments: [String], range: Range<Int>? = nil) async throws -> Data {
        var r = request("GET", url(segments))
        if let range { r.setValue("bytes=\(range.lowerBound)-\(range.upperBound - 1)", forHTTPHeaderField: "Range") }
        let (code, data) = try await send(r)
        guard code == 200 || code == 206 else { throw WebDavError(code: code) }
        if let range, code == 200 { return data.prefix(range.count) }   // plage ignorée par le serveur
        return data
    }

    /// GET avec l'ETag de la réponse ; nil si le fichier n'existe pas.
    public func getWithTag(_ segments: [String]) async throws -> (Data, String?)? {
        let (data, resp) = try await session.data(for: request("GET", url(segments)))
        let http = resp as? HTTPURLResponse
        switch http?.statusCode ?? 0 {
        case 200: return (data, http?.value(forHTTPHeaderField: "ETag"))
        case 404: return nil
        case let c: throw WebDavError(code: c)
        }
    }

    /// Petit fichier écrit d'un bloc : `If-Match: ifMatch`, ou `If-None-Match: *` (création) si nil.
    /// `false` sur 412 (modifié ou créé ailleurs entre-temps).
    public func putData(_ segments: [String], _ data: Data, mime: String, ifMatch: String?) async throws -> Bool {
        var r = request("PUT", url(segments))
        r.setValue(mime, forHTTPHeaderField: "Content-Type")
        r.setValue(String(data.count), forHTTPHeaderField: "Content-Length")
        if let ifMatch { r.setValue(ifMatch, forHTTPHeaderField: "If-Match") } else { r.setValue("*", forHTTPHeaderField: "If-None-Match") }
        r.httpBody = data
        let (code, _) = try await send(r)
        switch code {
        case 200, 201, 204: return true
        case 412: return false
        default: throw WebDavError(code: code)
        }
    }

    private static let listBody = #"<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:getlastmodified/><d:resourcetype/></d:prop></d:propfind>"#

    static func parseListing(_ xml: Data, dirPath: String) -> [DavEntry] {
        let p = MultistatusParser()
        let parser = XMLParser(data: xml)
        parser.shouldProcessNamespaces = true
        parser.delegate = p
        parser.parse()
        let me = dirPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        return p.rows.compactMap { row in
            let path = (row.href.removingPercentEncoding ?? row.href)
            let rel = (URL(string: row.href)?.path(percentEncoded: false) ?? path).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            guard rel != me, let name = rel.split(separator: "/").last.map(String.init) else { return nil }
            return DavEntry(name: name, isDir: row.collection, size: row.length, modified: row.modified)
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

    /// Envoi sans jamais écraser ni dupliquer : un fichier de même taille au chemin prévu est adopté ; sinon
    /// suffixe `_1`, `_2`… `persist` est appelé avec le chemin retenu, AVANT chaque PUT.
    /// `previousPath` reste accepté pour compatibilité (la règle de taille couvre la reprise).
    /// `adoptSameSize: false` (retouches) : tout fichier existant fait passer au suffixe suivant.
    public func uploadNoOverwrite(dir: [String], fileName: String, file: URL, size: Int, mime: String, previousPath: String?,
                                  adoptSameSize: Bool = true,
                                  persist: (String) async throws -> Void,
                                  onProgress: @escaping @Sendable (Int64) -> Void = { _ in }) async throws -> String {
        var attempt = 0
        while attempt <= 50 {
            let path = dir + [RemotePathPlanner.candidate(fileName, attempt: attempt)]
            let full = RemotePathPlanner.join(path)
            if let st = try await propfind(path) {
                // même jour, même nom, même taille : c'est cette photo, déjà envoyée (par nous, en reprise, ou par
                // l'autre client Android/macOS) → adoptée sans nouvel envoi ni doublon `_1`.
                if adoptSameSize, st.size == size { try await persist(full); return full }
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

private final class MultistatusParser: NSObject, XMLParserDelegate {
    struct Row { var href = "", length: Int?, modified: String?, collection = false }
    var rows: [Row] = []
    private var cur: Row?
    private var text = ""

    func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?,
                attributes: [String: String] = [:]) {
        text = ""
        if name == "response" { cur = Row() }
        if name == "collection" { cur?.collection = true }
    }
    func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }
    func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        switch name {
        case "href": cur?.href = t
        case "getcontentlength": cur?.length = Int(t)
        case "getlastmodified": cur?.modified = t.isEmpty ? nil : t
        case "response": if let c = cur { rows.append(c) }; cur = nil
        default: break
        }
        text = ""
    }
}

private final class UploadProgress: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let onProgress: @Sendable (Int64) -> Void
    init(_ f: @escaping @Sendable (Int64) -> Void) { onProgress = f }
    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64,
                    totalBytesSent: Int64, totalBytesExpectedToSend: Int64) { onProgress(totalBytesSent) }
}
