@testable import RPSyncCore
import XCTest

/// Faux serveur WebDAV en mémoire : MKCOL / PUT / PROPFIND, contrôle du Content-Length,
/// du chunked et d'If-None-Match ; code forcé pour simuler 401 / 507.
final class FakeDav: URLProtocol, @unchecked Sendable {
    private static let lock = NSLock()
    nonisolated(unsafe) static var files: [String: Int] = [:]
    nonisolated(unsafe) static var dirs: Set<String> = ["/"]
    nonisolated(unsafe) static var forceCode: Int?
    nonisolated(unsafe) static var puts: [URLRequest] = []
    nonisolated(unsafe) static var raceOnce: String?
    nonisolated(unsafe) static var contents: [String: Data] = [:]   // corps servis par GET
    nonisolated(unsafe) static var gets: [URLRequest] = []   // fichier créé par « quelqu'un d'autre » juste avant le PUT
    nonisolated(unsafe) static var etags: [String: String] = [:]

    static func reset() { lock.withLock { files = [:]; dirs = ["/"]; forceCode = nil; puts = []; raceOnce = nil; contents = [:]; gets = []; etags = [:] } }

    /// Fichier servi par GET (et visible au PROPFIND), dossiers parents créés.
    static func serve(_ path: String, _ d: Data) {
        lock.withLock {
            contents[path] = d; files[path] = d.count; etags[path] = "\"\(UUID().uuidString)\""
            var parts = path.split(separator: "/").dropLast()
            while !parts.isEmpty { dirs.insert("/" + parts.joined(separator: "/")); parts = parts.dropLast() }
        }
    }
    static func session() -> URLSession {
        let c = URLSessionConfiguration.ephemeral; c.protocolClasses = [FakeDav.self]; return URLSession(configuration: c)
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        let (code, body, tag) = Self.lock.withLock { () -> (Int, Data, String?) in
            let (c, b) = Self.handle(request)
            return (c, b, request.httpMethod == "GET" ? Self.etags[request.url!.path(percentEncoded: false)] : nil)
        }
        let resp = HTTPURLResponse(url: request.url!, statusCode: code, httpVersion: "HTTP/1.1", headerFields: tag.map { ["ETag": $0] } ?? [:])!
        client?.urlProtocol(self, didReceive: resp, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: body)
        client?.urlProtocolDidFinishLoading(self)
    }

    private static func handle(_ r: URLRequest) -> (Int, Data) {
        if r.httpMethod == "GET", forceCode == nil { return get(r) }
        let (code, text) = handleText(r)
        return (code, Data(text.utf8))
    }

    private static func get(_ r: URLRequest) -> (Int, Data) {
        gets.append(r)
        guard let d = contents[r.url!.path(percentEncoded: false)] else { return (404, Data()) }
        if let range = r.value(forHTTPHeaderField: "Range"), let m = range.firstMatch(of: #/bytes=(\d+)-(\d+)/#),
           let a = Int(m.1), let b = Int(m.2) {
            return (206, d.subdata(in: a..<min(b + 1, d.count)))
        }
        return (200, d)
    }

    private static func handleText(_ r: URLRequest) -> (Int, String) {
        if let c = forceCode { return (c, "") }
        var path = r.url!.path(percentEncoded: false)
        while path.count > 1 && path.hasSuffix("/") { path.removeLast() }
        let parent = path.split(separator: "/").dropLast().reduce("") { $0 + "/" + $1 }.ifEmpty("/")
        switch r.httpMethod {
        case "PROPFIND" where r.value(forHTTPHeaderField: "Depth") == "1":
            guard dirs.contains(path) else { return (404, "") }
            let prefix = path == "/" ? "/" : path + "/"
            let children = (dirs.filter { $0.hasPrefix(prefix) && $0 != path && !$0.dropFirst(prefix.count).contains("/") }.map { ($0, nil as Int?) }
                + files.filter { $0.key.hasPrefix(prefix) && !$0.key.dropFirst(prefix.count).contains("/") }.map { ($0.key, Optional($0.value)) })
            func enc(_ p: String) -> String { p.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed)! }
            let me = "<D:response><D:href>\(enc(prefix))</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>"
            let rows = children.map { p, size in
                size == nil
                    ? "<D:response><D:href>\(enc(p))/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>"
                    : "<D:response><D:href>\(enc(p))</D:href><D:propstat><D:prop><D:getcontentlength>\(size!)</D:getcontentlength><D:getlastmodified>Sat, 05 Dec 2026 10:00:00 GMT</D:getlastmodified><D:resourcetype/></D:prop></D:propstat></D:response>"
            }
            return (207, "<?xml version=\"1.0\"?><D:multistatus xmlns:D=\"DAV:\">" + me + rows.joined() + "</D:multistatus>")
        case "PROPFIND":
            if dirs.contains(path) { return (207, #"<d:multistatus xmlns:d="DAV:"><d:response><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response></d:multistatus>"#) }
            if let n = files[path] { return (207, "<D:multistatus xmlns:D=\"DAV:\"><D:response><D:propstat><D:prop><D:getcontentlength>\(n)</D:getcontentlength><D:resourcetype/></D:prop></D:propstat></D:response></D:multistatus>") }
            return (404, "")
        case "MKCOL":
            if dirs.contains(path) || files[path] != nil { return (405, "") }
            guard dirs.contains(parent) else { return (409, "") }
            dirs.insert(path); return (201, "")
        case "PUT":
            puts.append(r)
            if raceOnce == path { raceOnce = nil; files[path] = 1 }
            guard r.value(forHTTPHeaderField: "Transfer-Encoding") == nil, let len = r.value(forHTTPHeaderField: "Content-Length").flatMap(Int.init)
            else { return (411, "") }
            guard dirs.contains(parent) else { return (409, "") }
            if files[path] != nil && r.value(forHTTPHeaderField: "If-None-Match") == "*" { return (412, "") }
            if let m = r.value(forHTTPHeaderField: "If-Match"), etags[path] != m { return (412, "") }
            let body = r.httpBody ?? readAll(r.httpBodyStream)
            guard body?.count == len else { return (400, "corps ≠ Content-Length") }
            files[path] = len; contents[path] = body; etags[path] = "\"\(UUID().uuidString)\""
            return (201, "")
        default: return (405, "")
        }
    }

    private static func readAll(_ s: InputStream?) -> Data? {
        guard let s else { return nil }
        s.open(); defer { s.close() }
        var out = Data(), buf = [UInt8](repeating: 0, count: 65_536)
        while true { let k = s.read(&buf, maxLength: buf.count); if k <= 0 { break }; out.append(buf, count: k) }
        return out
    }
}

private extension String { func ifEmpty(_ d: String) -> String { isEmpty ? d : self } }

final class WebDavClientTests: XCTestCase {
    private let dir = ["Photos", "EOS RP", "2026", "2026-11-01"]
    private var file: URL!

    override func setUpWithError() throws {
        FakeDav.reset()
        file = FileManager.default.temporaryDirectory.appendingPathComponent("dav-\(UUID()).CR3")
        try Data((0..<1_234_567).map { UInt8($0 % 251) }).write(to: file)
    }
    override func tearDown() { try? FileManager.default.removeItem(at: file) }

    private func client() -> WebDavClient {
        WebDavClient(session: FakeDav.session(), base: URL(string: "https://123.connect.kdrive.infomaniak.com/")!,
                     user: "me@example.com", password: "app-password")
    }

    private func upload(_ c: WebDavClient, previous: String? = nil, persisted: Recorder<String> = Recorder()) async throws -> String {
        try await c.uploadNoOverwrite(dir: dir, fileName: "IMG_0001.CR3", file: file, size: 1_234_567, mime: "image/x-canon-cr3",
                                      previousPath: previous, persist: { persisted.add($0) })
    }

    func testMkcolPutPropfindWithExactLengthAndNoOverwriteHeader() async throws {
        let c = client()
        try await c.ensureDirs(dir)
        let full = try await upload(c)
        XCTAssertEqual(full, "/Photos/EOS RP/2026/2026-11-01/IMG_0001.CR3")
        let put = try XCTUnwrap(FakeDav.puts.first)
        XCTAssertEqual(FakeDav.puts.count, 1)
        XCTAssertEqual(put.value(forHTTPHeaderField: "Content-Length"), "1234567")
        XCTAssertNil(put.value(forHTTPHeaderField: "Transfer-Encoding"))
        XCTAssertEqual(put.value(forHTTPHeaderField: "If-None-Match"), "*")
        XCTAssertTrue(put.value(forHTTPHeaderField: "Authorization")?.hasPrefix("Basic ") ?? false)
        let st = try await c.propfind(dir + ["IMG_0001.CR3"])
        XCTAssertEqual(st, DavStat(size: 1_234_567, isDir: false))
        XCTAssertEqual(FakeDav.files["/Photos/EOS RP/2026/2026-11-01/IMG_0001.CR3"], 1_234_567)
    }

    func testExistingNameGetsSuffixAndPathIsPersistedBeforePut() async throws {
        let c = client(); try await c.ensureDirs(dir)
        FakeDav.files["/Photos/EOS RP/2026/2026-11-01/IMG_0001.CR3"] = 99
        let persisted = Recorder<String>()
        let full = try await upload(c, persisted: persisted)
        XCTAssertEqual(full, "/Photos/EOS RP/2026/2026-11-01/IMG_0001_1.CR3")
        XCTAssertEqual(persisted.all, [full])
        XCTAssertEqual(FakeDav.files["/Photos/EOS RP/2026/2026-11-01/IMG_0001.CR3"], 99, "rien d'écrasé")
    }

    func testResumeRecognisesOwnPreviousUpload() async throws {
        let c = client(); try await c.ensureDirs(dir)
        let first = try await upload(c)
        let again = try await upload(c, previous: first)
        XCTAssertEqual(again, first)
        XCTAssertEqual(FakeDav.puts.count, 1)
    }

    func testSameFileAlreadyThereIsAdoptedNotDuplicated() async throws {
        let c = client(); try await c.ensureDirs(dir)
        FakeDav.files["/Photos/EOS RP/2026/2026-11-01/IMG_0001.CR3"] = 1_234_567   // envoyé par l'autre client
        let persisted = Recorder<String>()
        let full = try await upload(c, persisted: persisted)
        XCTAssertEqual(full, "/Photos/EOS RP/2026/2026-11-01/IMG_0001.CR3")
        XCTAssertEqual(FakeDav.puts.count, 0, "aucun envoi")
        XCTAssertEqual(persisted.all, [full])
    }

    func testRaceOn412MovesToNextName() async throws {
        let c = client(); try await c.ensureDirs(dir)
        FakeDav.raceOnce = "/Photos/EOS RP/2026/2026-11-01/IMG_0001.CR3"
        let full = try await upload(c)
        XCTAssertEqual(full, "/Photos/EOS RP/2026/2026-11-01/IMG_0001_1.CR3")
    }

    func testEnsureDirsIsIdempotentAndRefusesFileInTheWay() async throws {
        let c = client()
        try await c.ensureDirs(dir); try await c.ensureDirs(dir)
        XCTAssertTrue(FakeDav.dirs.contains("/Photos/EOS RP/2026/2026-11-01"))
        FakeDav.files["/Other"] = 3
        do { try await c.ensureDirs(["Other", "x"]); XCTFail() } catch let e as WebDavError { XCTAssertEqual(e.code, 409) }
    }

    func testAuthAndQuotaErrorsAreFatalAndReadable() async throws {
        FakeDav.forceCode = 401
        do { try await client().ensureDirs(dir); XCTFail() } catch let e as WebDavError {
            XCTAssertTrue(e.fatal); XCTAssertTrue(e.description.contains("401"))
        }
        FakeDav.forceCode = 507
        do { _ = try await upload(client()); XCTFail() } catch let e as WebDavError {
            XCTAssertTrue(e.fatal); XCTAssertTrue(e.description.contains("quota"))
        }
        FakeDav.forceCode = 503
        do { _ = try await client().propfind(dir); XCTFail() } catch let e as WebDavError { XCTAssertFalse(e.fatal) }
    }

    func testParseStat() {
        XCTAssertEqual(WebDavClient.parseStat("<a:getcontentlength xmlns:a=\"DAV:\"> 42 </a:getcontentlength><a:resourcetype/>"),
                       DavStat(size: 42, isDir: false))
        XCTAssertEqual(WebDavClient.parseStat("<d:resourcetype><d:collection /></d:resourcetype>"), DavStat(size: nil, isDir: true))
    }
}

final class KDriveCheckTests: XCTestCase {
    private func dav() -> WebDavClient {
        WebDavClient(session: FakeDav.session(), base: URL(string: "https://1.connect.kdrive.infomaniak.com")!, user: "me", password: "pw")
    }

    func testMessages() async {
        FakeDav.reset()
        var m = await KDriveCheck.run(dav(), root: "/Photos")
        XCTAssertEqual(m, .ok("Connexion réussie. Le dossier /Photos sera créé au premier envoi."))
        FakeDav.dirs.insert("/Photos")
        m = await KDriveCheck.run(dav(), root: "/Photos")
        XCTAssertEqual(m, .ok("Connexion réussie. Dossier /Photos trouvé."))
        FakeDav.forceCode = 401
        m = await KDriveCheck.run(dav(), root: "/Photos")
        XCTAssertEqual(m, .failed("kDrive a refusé l'identifiant ou le mot de passe"))
        FakeDav.reset()
    }
}

final class WebDavListTests: XCTestCase {
    private func dav() -> WebDavClient {
        WebDavClient(session: FakeDav.session(), base: URL(string: "https://1.connect.kdrive.infomaniak.com")!, user: "me", password: "pw")
    }
    override func setUp() { FakeDav.reset() }

    func testListsDirectChildrenWithSizesAndDecodedNames() async throws {
        FakeDav.serve("/Photos/EOS RP/2026/2026-12-05/IMG_1.JPG", Data("abcdef".utf8))
        FakeDav.serve("/Photos/EOS RP/2026/2026-12-05/MVI 2.MP4", Data("xyz".utf8))
        FakeDav.serve("/Photos/EOS RP/2026/2026-12-06/IMG_3.JPG", Data("q".utf8))
        let days = try await dav().list(["Photos", "EOS RP", "2026"])
        XCTAssertEqual(days.map(\.name).sorted(), ["2026-12-05", "2026-12-06"])
        XCTAssertTrue(days.allSatisfy(\.isDir))
        let files = try await dav().list(["Photos", "EOS RP", "2026", "2026-12-05"]).sorted { $0.name < $1.name }
        XCTAssertEqual(files.map(\.name), ["IMG_1.JPG", "MVI 2.MP4"])
        XCTAssertEqual(files.map(\.size), [6, 3])
        XCTAssertFalse(files[0].isDir)
        XCTAssertEqual(files[0].modified, "Sat, 05 Dec 2026 10:00:00 GMT")
        XCTAssertEqual(FakeDav.puts.count, 0, "lecture seule")
    }

    func testMissingFolderListsNothing() async throws {
        let l = try await dav().list(["Photos", "EOS RP"])
        XCTAssertEqual(l, [])
    }

    func testRangeGetAndFullGet() async throws {
        FakeDav.serve("/Photos/a.JPG", Data("0123456789".utf8))
        let head = try await dav().get(["Photos", "a.JPG"], range: 0..<4)
        XCTAssertEqual(head, Data("0123".utf8))
        XCTAssertEqual(FakeDav.gets.last?.value(forHTTPHeaderField: "Range"), "bytes=0-3")
        let all = try await dav().get(["Photos", "a.JPG"])
        XCTAssertEqual(all, Data("0123456789".utf8))
        do { _ = try await dav().get(["Photos", "absent.JPG"]); XCTFail() } catch let e as WebDavError { XCTAssertEqual(e.code, 404) }
    }

    func testParsesKDriveStyleMultistatus() {
        let xml = """
        <?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>/Photos/</d:href>
        <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        <d:response><d:href>/Photos/IMG%201.JPG</d:href><d:propstat><d:prop><d:getcontentlength>42</d:getcontentlength>
        <d:resourcetype/></d:prop></d:propstat></d:response></d:multistatus>
        """
        XCTAssertEqual(WebDavClient.parseListing(Data(xml.utf8), dirPath: "/Photos"),
                       [DavEntry(name: "IMG 1.JPG", isDir: false, size: 42, modified: nil)])
    }
}
