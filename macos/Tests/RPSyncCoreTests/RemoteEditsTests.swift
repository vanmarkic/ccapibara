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
        XCTAssertEqual(RemoteEdits.original(of: "IMG_4847_sig.jpg"), "IMG_4847", "versions signature d'Android 0.6")
        XCTAssertEqual(RemoteEdits.original(of: "IMG_4847_sig_1.jpg"), "IMG_4847")
        XCTAssertEqual(RemoteEdits.original(of: "IMG_4847_lc.jpg"), "IMG_4847", "exports LightCraft (décision 2026-12-07)")
        XCTAssertEqual(RemoteEdits.original(of: "IMG_4847_lc_2.JPG"), "IMG_4847")
        XCTAssertEqual(RemoteEdits.defaultLabel("IMG_4847_lc_2.JPG"), "LightCraft")
        XCTAssertNil(RemoteEdits.defaultLabel("IMG_4847_sig.jpg"))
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

    func testSigAndAutoVersionsAreOrderedByKindThenNumber() {
        let g = RemoteEdits.group([p("IMG_1.JPG"), p("IMG_1_lc.jpg"), p("IMG_1_sig_1.jpg"), p("IMG_1_auto.jpg"), p("IMG_1_sig.jpg")])
        XCTAssertEqual(g.photos.map(\.name), ["IMG_1.JPG"])
        XCTAssertEqual(g.edits[p("IMG_1.JPG").path]?.map(\.name), ["IMG_1_auto.jpg", "IMG_1_sig.jpg", "IMG_1_sig_1.jpg", "IMG_1_lc.jpg"])
    }

    func testVersionLabels() {
        XCTAssertEqual(Words.versions(labels: []), ["Original"])
        XCTAssertEqual(Words.versions(labels: [nil, nil]), ["Original", "Retouchée", "Retouchée 2"])
        XCTAssertEqual(Words.versions(labels: ["Signature +0,30 IL", nil]), ["Original", "Signature +0,30 IL", "Retouchée 2"])
    }

    func testLabelFromExifDescription() {
        XCTAssertEqual(EditLabel.parse(#"{"rpsync":1,"label":"Signature +0,30 IL","strength":0.5,"ev":0.3,"contrast":0.0,"highlights":0.3}"#),
                       "Signature +0,30 IL")
        XCTAssertNil(EditLabel.parse("Canon EOS RP"))
        XCTAssertNil(EditLabel.parse(#"{"rpsync":2,"label":"x"}"#))
        XCTAssertNil(EditLabel.parse(nil))
        XCTAssertEqual(EditLabel.describe(label: "Baguette Auto", params: AutoTone.Params(ev: 0.3)),
                       #"{"rpsync":1,"label":"Baguette Auto","strength":0.5,"ev":0.3,"contrast":0.0,"highlights":0.3}"#)
    }

    func testOffsetWording() {
        XCTAssertEqual(Words.offset(Offset(ev: 0.3)), "+0,30 IL")
        XCTAssertEqual(Words.offset(Offset(ev: -0.15, contrast: 0.2)), "−0,15 IL, contraste +0,20")
        XCTAssertEqual(Words.offset(Offset(contrast: -0.1)), "contraste −0,10")
    }
}
