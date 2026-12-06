@testable import RPSyncCore
import XCTest

final class RemoteEditsTests: XCTestCase {
    private func p(_ name: String, day: String = "2026-12-05") -> RemotePhoto {
        RemotePhoto(path: "/Photos/EOS RP/2026/\(day)/\(name)", name: name, day: day, size: 1, modified: nil)
    }

    func testEditNamesAreRecognised() {
        XCTAssertEqual(RemoteEdits.original(of: "IMG_4739_auto.jpg"), "IMG_4739")
        XCTAssertEqual(RemoteEdits.original(of: "IMG_4739_auto_2.JPG"), "IMG_4739")
        XCTAssertEqual(RemoteEdits.original(of: "my_auto_photo_auto_1.jpeg"), "my_auto_photo")
        XCTAssertNil(RemoteEdits.original(of: "IMG_4739.JPG"))
        XCTAssertNil(RemoteEdits.original(of: "IMG_4739_auto.CR3"), "seules les retouches JPEG")
        XCTAssertNil(RemoteEdits.original(of: "IMG_4739_autox.jpg"))
    }

    func testEditsAreAttachedToTheirOriginalAndOrdered() {
        let all = [p("IMG_2.JPG"), p("IMG_1_auto_1.jpg"), p("IMG_1.CR3"), p("IMG_1.JPG"), p("IMG_1_auto.jpg"),
                   p("IMG_9_auto.jpg"), p("IMG_1_auto.jpg", day: "2026-12-06")]
        let g = RemoteEdits.group(all)
        XCTAssertEqual(g.photos.map(\.name), ["IMG_2.JPG", "IMG_1.CR3", "IMG_1.JPG", "IMG_9_auto.jpg", "IMG_1_auto.jpg"],
                       "retouches rattachées retirées de la grille ; orphelines gardées")
        XCTAssertEqual(g.edits[p("IMG_1.JPG").path]?.map(\.name), ["IMG_1_auto.jpg", "IMG_1_auto_1.jpg"])
        XCTAssertEqual(g.edits[p("IMG_1.CR3").path]?.map(\.name), ["IMG_1_auto.jpg", "IMG_1_auto_1.jpg"])
        XCTAssertNil(g.edits[p("IMG_2.JPG").path])
        XCTAssertNil(g.edits[p("IMG_9_auto.jpg").path])
    }

    func testSectionsCountOnlyGridPhotos() {
        let s = RemoteSection.build([p("IMG_1.JPG"), p("IMG_1_auto.jpg")])
        XCTAssertEqual(s.first?.photos.map(\.name), ["IMG_1.JPG"])
        XCTAssertEqual(s.first?.edits(for: p("IMG_1.JPG")).map(\.name), ["IMG_1_auto.jpg"])
        XCTAssertEqual(s.first?.subtitle, Words.count(1))
    }

    func testCameraPhotosFindTheirEditsByDayAndName() {
        let all = [p("IMG_1.JPG"), p("IMG_1_auto.jpg")]
        let byDay = RemoteEdits.byDayAndName(all)
        XCTAssertEqual(byDay[RemoteEdits.dayAndName(remotePath: "/Photos/EOS RP/2026/2026-12-05/IMG_1.JPG")!]?.map(\.name), ["IMG_1_auto.jpg"])
        XCTAssertNil(RemoteEdits.dayAndName(remotePath: nil))
        XCTAssertNil(RemoteEdits.dayAndName(remotePath: "IMG_1.JPG"))
    }

    func testVersionLabels() {
        XCTAssertEqual(Words.versions(edits: 0), ["Original"])
        XCTAssertEqual(Words.versions(edits: 2), ["Original", "Retouchée", "Retouchée 2"])
    }

    func testOffsetWording() {
        XCTAssertEqual(Words.offset(Offset(ev: 0.3)), "+0,30 IL")
        XCTAssertEqual(Words.offset(Offset(ev: -0.15, contrast: 0.2)), "−0,15 IL, contraste +0,20")
        XCTAssertEqual(Words.offset(Offset(contrast: -0.1)), "contraste −0,10")
    }
}
