@testable import RPSyncCore
import XCTest

final class RemoteLibraryTests: XCTestCase {
    private var base: URL!
    private let jpg = StubCameraSample.binary("IMG_4739.JPG")
    private let day = "/Photos/EOS RP/2026/2026-12-05"

    override func setUp() {
        FakeDav.reset()
        base = FileManager.default.temporaryDirectory.appendingPathComponent("rl-\(UUID())")
        FakeDav.serve("\(day)/IMG_4739.JPG", jpg)
        FakeDav.serve("\(day)/MVI_4738.MP4", Data(count: 500))
        FakeDav.serve("/Photos/EOS RP/2026/2026-12-06/IMG_4800.JPG", jpg)
        FakeDav.serve("/Photos/EOS RP/2026/notes.txt", Data("x".utf8))          // hors rangement : ignoré
        FakeDav.serve("/Photos/EOS RP/2026/divers/IMG_9.JPG", jpg)              // dossier non daté : ignoré
        FakeDav.serve("\(day)/IMG_4739.xmp", Data("<x:xmpmeta/>".utf8))         // réglages LightCraft : pas une photo
        FakeDav.serve("\(day)/.DS_Store", Data(count: 4))
    }
    override func tearDown() { try? FileManager.default.removeItem(at: base) }

    private func library(configured: Bool = true) -> RemoteLibrary {
        let dav = WebDavClient(session: FakeDav.session(), base: URL(string: "https://1.connect.kdrive.infomaniak.com")!, user: "me", password: "pw")
        return RemoteLibrary(cacheDir: base, target: { configured ? BackupTarget(dav: dav, root: "/Photos") : nil })
    }

    func testRefreshWalksYearsAndDaysAndSavesTheListing() async throws {
        let l = try await library().refresh()
        XCTAssertEqual(l.photos.map(\.name), ["IMG_4800.JPG", "IMG_4739.JPG", "MVI_4738.MP4"])
        XCTAssertEqual(l.photos.first?.day, "2026-12-06")
        XCTAssertEqual(l.photos.last?.path, "\(day)/MVI_4738.MP4")
        XCTAssertEqual(l.photos[1].size, jpg.count)
        XCTAssertEqual(library().cachedListing()?.photos, l.photos, "relue depuis le disque hors connexion")
        XCTAssertTrue(FakeDav.puts.isEmpty)
    }

    func testThumbnailReadsOnlyTheHeadOnceAndSkipsVideos() async throws {
        let lib = library()
        let l = try await lib.refresh()
        let photo = l.photos[1], video = l.photos[2]
        let t = try await lib.thumbnail(photo)
        XCTAssertEqual(t?.prefix(2), Data([0xFF, 0xD8]))
        XCTAssertEqual(FakeDav.gets.last?.value(forHTTPHeaderField: "Range"), "bytes=0-65535")
        let n = FakeDav.gets.count
        _ = try await lib.thumbnail(photo)
        XCTAssertEqual(FakeDav.gets.count, n, "servie depuis le cache")
        XCTAssertNotNil(lib.cachedThumbnail(photo))
        let v = try await lib.thumbnail(video)
        XCTAssertNil(v); XCTAssertEqual(FakeDav.gets.count, n, "pas de téléchargement pour une vidéo")
    }

    func testFullImageDownloadedOnceThenCached() async throws {
        let lib = library()
        let photo = try await lib.refresh().photos[1]
        let d = try await lib.full(photo)
        XCTAssertEqual(d, jpg)
        let n = FakeDav.gets.count
        _ = try await lib.full(photo)
        XCTAssertEqual(FakeDav.gets.count, n)
        XCTAssertEqual(lib.cachedFull(photo), jpg)
    }

    func testNotConfigured() async {
        do { _ = try await library(configured: false).refresh(); XCTFail() } catch let e as RemoteLibrary.NotConfigured { _ = e } catch { XCTFail("\(error)") }
    }

    func testEditLabelReadFromTheHeadOnceThenCached() async throws {
        let desc = EditLabel.describe(label: "Signature +0,30 IL", params: AutoTone.Params(ev: 0.3))
        let edit = try ToneRenderer.render(jpg, curve: AutoTone.analyze([0xFF80_8080]), description: desc)
        FakeDav.serve("\(day)/IMG_4739_sig.jpg", edit)
        let lib = library()
        let p = RemotePhoto(path: "\(day)/IMG_4739_sig.jpg", name: "IMG_4739_sig.jpg", day: "2026-12-05", size: edit.count, modified: nil)
        let label = await lib.label(p)
        XCTAssertEqual(label, "Signature +0,30 IL")
        XCTAssertEqual(FakeDav.gets.last?.value(forHTTPHeaderField: "Range"), "bytes=0-65535")
        let n = FakeDav.gets.count
        let again = await lib.label(p)
        XCTAssertEqual(again, "Signature +0,30 IL"); XCTAssertEqual(FakeDav.gets.count, n, "en cache")
        let plain = RemotePhoto(path: "\(day)/IMG_4739.JPG", name: "IMG_4739.JPG", day: "2026-12-05", size: jpg.count, modified: nil)
        let none = await lib.label(plain)
        XCTAssertNil(none, "pas de description RP Sync : « Retouchée »")
    }
}

final class RemoteSectionTests: XCTestCase {
    func testGroupsByDayKeepingOrder() {
        let today = ISO8601DateFormatter().date(from: "2026-12-06T12:00:00Z")!
        let p = { (n: String, d: String) in RemotePhoto(path: "/x/\(d)/\(n)", name: n, day: d, size: 1, modified: nil) }
        let s = RemoteSection.build([p("IMG_2.JPG", "2026-12-06"), p("MVI_1.MP4", "2026-12-06"), p("IMG_0.JPG", "2026-12-05")], today: today)
        XCTAssertEqual(s.map(\.title), ["Aujourd'hui", "Hier"])
        XCTAssertEqual(s[0].photos.map(\.name), ["IMG_2.JPG", "MVI_1.MP4"])
        XCTAssertEqual(s[0].subtitle, "1 photo · 1 vidéo")
    }

}
