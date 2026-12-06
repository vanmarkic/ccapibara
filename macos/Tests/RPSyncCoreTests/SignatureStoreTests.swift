@testable import RPSyncCore
import XCTest

final class SignatureStoreTests: XCTestCase {
    private let path = "/Photos/EOS RP/.rpsync/signature.json"
    private let cache = MemoryStore()
    private var online = true

    override func setUp() { FakeDav.reset() }

    private func store() -> SignatureStore {
        let dav = WebDavClient(session: FakeDav.session(), base: URL(string: "https://1.connect.kdrive.infomaniak.com")!, user: "me", password: "pw")
        let on = online
        return SignatureStore(target: { on ? BackupTarget(dav: dav, root: "/Photos") : nil }, cache: cache)
    }
    private var remote: Signature? { SignatureCodec.decode(FakeDav.contents[path].map { String(decoding: $0, as: UTF8.self) }) }

    func testNoFileYieldsDefaultAndFirstUpdateCreatesIt() async throws {
        let s = store()
        let sig = await s.load()
        XCTAssertEqual(sig, Signature())
        _ = try await s.update { var x = $0; x.base.ev = 0.15; return x }
        XCTAssertEqual(FakeDav.puts.last?.value(forHTTPHeaderField: "If-None-Match"), "*")
        XCTAssertEqual(remote?.base.ev, 0.15)
    }

    func testReadsTheFileWrittenByAndroid() async {
        FakeDav.serve(path, Data(#"{"version":1,"enabled":true,"strength":0.5,"ev":0.3,"contrast":-0.2,"highlights":0.3}"#.utf8))
        let sig = await store().load()
        XCTAssertEqual(sig.base.ev, 0.3); XCTAssertEqual(sig.base.contrast, -0.2)
    }

    func testConcurrentChangeIsMergedNotLost() async throws {
        FakeDav.serve(path, Data(SignatureCodec.encode(Signature()).utf8))
        let s = store()
        _ = await s.load()
        // le téléphone change le contraste entre-temps
        var phone = Signature(); phone.base.contrast = 0.4
        FakeDav.serve(path, Data(SignatureCodec.encode(phone).utf8))
        let out = try await s.update { var x = $0; x.base.ev = 0.3; return x }
        XCTAssertEqual(out.base.ev, 0.3); XCTAssertEqual(out.base.contrast, 0.4, "modification du téléphone conservée")
        XCTAssertEqual(remote, out)
        XCTAssertNotNil(FakeDav.puts.last?.value(forHTTPHeaderField: "If-Match"))
    }

    func testOfflineUsesTheLastKnownSignature() async throws {
        FakeDav.serve(path, Data(#"{"version":1,"ev":0.45}"#.utf8))
        _ = await store().load()
        online = false
        let sig = await store().load()
        XCTAssertEqual(sig.base.ev, 0.45)
        do { _ = try await store().update { $0 }; XCTFail("hors ligne : rien n'est écrit") } catch {}
    }

    func testFutureVersionIsNeverOverwritten() async {
        FakeDav.serve(path, Data(#"{"version":2,"ev":0.9}"#.utf8))
        let s = store()
        let sig = await s.load()
        XCTAssertEqual(sig, Signature())
        do { _ = try await s.update { $0 }; XCTFail("format plus récent : refusé") } catch {}
        XCTAssertTrue(FakeDav.puts.isEmpty)
    }
}
