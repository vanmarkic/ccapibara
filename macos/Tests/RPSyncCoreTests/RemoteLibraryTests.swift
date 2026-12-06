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
}
