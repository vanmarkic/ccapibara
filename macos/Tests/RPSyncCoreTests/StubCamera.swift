import Foundation

/// Faux boîtier branché dans URLSession : réponses par chemin, requêtes enregistrées.
final class StubCamera: URLProtocol, @unchecked Sendable {
    struct Reply { var status = 200; var headers: [String: String] = [:]; var body = Data() }
    typealias Handler = @Sendable (URLRequest) -> Reply

    private static let lock = NSLock()
    nonisolated(unsafe) private static var handler: Handler = { _ in Reply(status: 404) }
    nonisolated(unsafe) private static var log: [URLRequest] = []

    static func install(_ h: @escaping Handler) { lock.withLock { handler = h; log = [] } }
    static var requests: [URLRequest] { lock.withLock { log } }

    static func session() -> URLSession {
        let c = URLSessionConfiguration.ephemeral
        c.protocolClasses = [StubCamera.self]
        return URLSession(configuration: c)
    }

    static func sample(_ name: String) -> Data {
        let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        return (try? Data(contentsOf: repo.appendingPathComponent("docs/ccapi-samples/json/\(name)"))) ?? Data()
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        let h = Self.lock.withLock { Self.log.append(request); return Self.handler }
        let r = h(request)
        var headers = r.headers
        headers["Content-Length"] = headers["Content-Length"] ?? String(r.body.count)
        let resp = HTTPURLResponse(url: request.url!, statusCode: r.status, httpVersion: "HTTP/1.1", headerFields: headers)!
        client?.urlProtocol(self, didReceive: resp, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: r.body)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}
