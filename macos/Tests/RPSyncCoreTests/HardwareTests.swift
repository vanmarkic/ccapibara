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

/// Validation USB-C sur le RP réel (Feature 3). Ignoré sauf RPSYNC_USB=1. Lecture seule ; copie en dossier temporaire.
final class UsbHardwareTests: XCTestCase {
    func testUsbEndToEndAndSameKeyAsWifi() async throws {
        guard ProcessInfo.processInfo.environment["RPSYNC_USB"] == "1" else { throw XCTSkip("RPSYNC_USB non défini") }
        let attached = Recorder<ImageCaptureCamera>()
        let watcher = UsbWatcher(onAttach: { attached.add($0) }, onDetach: {})
        await MainActor.run { watcher.start() }
        let t0 = Date()
        while attached.all.isEmpty && Date().timeIntervalSince(t0) < 30 { try await Task.sleep(nanoseconds: 200_000_000) }
        let cam = try XCTUnwrap(attached.all.first, "aucun boîtier USB en 30 s")
        print("HW-USB | \(cam.model), catalogue en \(Int(Date().timeIntervalSince(t0) * 1000)) ms")
        defer { Task { @MainActor in watcher.stop() } }

        let transport = PtpTransport(camera: cam, scheduler: CameraRequestScheduler(classify: classifyCameraError))
        let index = try PhotoIndex(path: ":memory:")
        let indexer = CardIndexer(index: index, source: transport)
        let caps = try await transport.discover()
        let fresh = try await indexer.refresh(roots: caps.contentsRoots, priority: .visible)
        print("HW-USB | \(fresh.count) fichiers indexés")
        let row = try XCTUnwrap(index.all().first { $0.name == "IMG_4739.JPG" })
        XCTAssertEqual(row.cardPath, "sd/100CANON/IMG_4739.JPG")
        let maybe = await indexer.enrich(row, priority: .visible)
        let enriched = try XCTUnwrap(maybe)
        print("HW-USB | IMG_4739 : \(enriched.size ?? -1) o, date \(enriched.captureDate ?? "?") → \(enriched.uid)")
        XCTAssertEqual(enriched.uid, "k:cc2befb42e5378eeb82b350975d0cf83", "même clé qu'en Wi-Fi")

        let root = FileManager.default.temporaryDirectory.appendingPathComponent("hwusb-\(UUID())")
        defer { try? FileManager.default.removeItem(at: root) }
        let loader = PreviewLoader(cache: MediaCache(base: root.appendingPathComponent("cache")), index: index, source: transport)
        let thumb = try await loader.thumbnail(enriched)
        XCTAssertEqual(thumb.prefix(2), Data([0xFF, 0xD8]))
        let dl = PhotoDownloader(index: index, source: transport, root: root, isConnected: { true }, enrich: { _ in nil })
        let t1 = Date()
        let local = try await dl.ensureLocal(enriched, priority: .fullscreen)
        print("HW-USB | original en \(Int(Date().timeIntervalSince(t1) * 1000)) ms → \(local.localPath ?? "?")")
        XCTAssertEqual(local.state, .downloaded); XCTAssertEqual(local.localSize, 3_372_215)
        let full = try Data(contentsOf: URL(fileURLWithPath: local.localPath!))
        let part = URL(fileURLWithPath: local.localPath! + ".part")
        try full.prefix(1_000_000).write(to: part)
        let r = try await transport.download(enriched.cardPath, to: part, priority: .fullscreen) { _, _ in }
        XCTAssertTrue(r.resumed); XCTAssertEqual(try Data(contentsOf: part), full)
    }
}

/// Recherche réelle sur le réseau du Mac (Feature 5). Ignoré sauf RPSYNC_SCAN=1. TCP + GET /ccapi seulement.
final class ScanHardwareTests: XCTestCase {
    func testRealScan() async throws {
        guard ProcessInfo.processInfo.environment["RPSYNC_SCAN"] == "1" else { throw XCTSkip("RPSYNC_SCAN non défini") }
        let start = Date()
        let t = await CameraFinder(store: MemoryStore()).find(manual: nil)
        let s = Date().timeIntervalSince(start)
        print("SCAN : \(t?.id ?? "aucun appareil") en \(String(format: "%.1f", s)) s")
        XCTAssertLessThan(s, 10)
    }
}
