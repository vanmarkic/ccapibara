@testable import RPSyncCore
import XCTest

/// Validation sur le boîtier réel (tâche 15). Ignorés sauf si RPSYNC_CAMERA=IP:port.
/// Lecture seule côté boîtier : uniquement des GET ; les originaux vont dans un dossier temporaire.
final class HardwareTests: XCTestCase {
    private var target: CameraTarget!
    private var client: CcapiClient!
    private var root: URL!

    override func setUpWithError() throws {
        guard let a = ProcessInfo.processInfo.environment["RPSYNC_CAMERA"], let t = CameraTarget(address: a) else {
            throw XCTSkip("RPSYNC_CAMERA non défini")
        }
        target = t
        let ep = CameraEndpoint.local(t)
        client = CcapiClient(scheduler: CameraRequestScheduler(classify: classifyCameraError)) { ep }
        root = FileManager.default.temporaryDirectory.appendingPathComponent("hw-\(UUID())")
    }

    private func log(_ s: String) { print("HW | \(s)") }

    private func timed<T>(_ label: String, _ f: () async throws -> T) async rethrows -> T {
        let t0 = Date(); let r = try await f()
        log("\(label) : \(Int(Date().timeIntervalSince(t0) * 1000)) ms"); return r
    }

    func testEndToEndReadOnly() async throws {
        let ok = await timed("ping") { await client.ping() }
        XCTAssertTrue(ok)
        let caps = try await timed("discover") { try await client.discover() }
        log("modèle \(caps.model ?? "?") ; racines \(caps.contentsRoots)")
        XCTAssertEqual(caps.model, "Canon EOS RP")

        let index = try PhotoIndex(path: ":memory:")
        let indexer = CardIndexer(index: index, source: client)
        let fresh = try await timed("indexation") { try await indexer.refresh(roots: caps.contentsRoots, priority: .visible) }
        log("\(fresh.count) fichiers sur la carte")
        XCTAssertFalse(fresh.isEmpty)
        let again = try await timed("réindexation (dossiers inchangés)") { try await indexer.refresh(roots: caps.contentsRoots) }
        XCTAssertEqual(again, [])

        // enrichissement limité aux 3 plus récents pour rester court sur un Wi-Fi faible
        let rows = try index.all()
        let jpg = try XCTUnwrap(rows.last { $0.ext == "JPG" }, "aucun JPG sur la carte")
        let enriched = try await timed("info + clé définitive \(jpg.name)") { await indexer.enrich(jpg, priority: .visible) }
        let photo = try XCTUnwrap(enriched)
        log("\(photo.name) : \(photo.size ?? -1) o, date « \(photo.captureDate ?? "?") » → jour \(photo.dayKey ?? "?") ; \(Words.captured(photo.captureDate) ?? "?")")
        XCTAssertNotNil(photo.dayKey)

        let loader = PreviewLoader(cache: MediaCache(base: root.appendingPathComponent("cache")), index: index, source: client)
        let thumb = try await timed("vignette") { try await loader.thumbnail(photo) }
        let display = try await timed("aperçu display") { try await loader.display(photo) }
        log("vignette \(thumb.count) o, aperçu \(display.count) o")
        XCTAssertEqual(thumb.prefix(2), Data([0xFF, 0xD8])); XCTAssertEqual(display.prefix(2), Data([0xFF, 0xD8]))

        if let mp4 = rows.first(where: { $0.ext == "MP4" }) {
            let d = try await timed("aperçu MP4 (repli vignette)") { try await loader.display(mp4) }
            XCTAssertEqual(d.prefix(2), Data([0xFF, 0xD8]))
        } else { log("pas de MP4 sur la carte : repli non testé") }

        let dl = PhotoDownloader(index: index, source: client, root: root, isConnected: { true }, enrich: { _ in nil })
        let local = try await timed("original \(photo.name)") { try await dl.ensureLocal(photo, priority: .fullscreen) }
        XCTAssertEqual(local.state, .downloaded)
        XCTAssertEqual(local.localSize, photo.size)
        log("copié vers \(local.localPath ?? "?")")

        // reprise : on tronque la copie en .part et on relance
        let path = try XCTUnwrap(local.localPath)
        let part = URL(fileURLWithPath: path + ".part")
        let full = try Data(contentsOf: URL(fileURLWithPath: path))
        try full.prefix(full.count / 2).write(to: part)
        let r = try await timed("reprise Range") { try await client.download(photo.cardPath, to: part, priority: .fullscreen) }
        log("reprise : resumed=\(r.resumed) écrit=\(r.written) attendu=\(r.expected ?? -1)")
        XCTAssertEqual(try Data(contentsOf: part), full)
        try? FileManager.default.removeItem(at: root)
    }
}
