@testable import RPSyncCore
import XCTest

final class WordsTests: XCTestCase {
    private let today = ISO8601DateFormatter().date(from: "2026-12-06T12:00:00Z")!

    func testDayLabels() {
        XCTAssertEqual(Words.day("2026-12-06", today: today), "Aujourd'hui")
        XCTAssertEqual(Words.day("2026-12-05", today: today), "Hier")
        XCTAssertEqual(Words.day("2026-12-03", today: today), "Jeudi 3 décembre")
        XCTAssertEqual(Words.day("2025-12-03", today: today), "Mercredi 3 décembre 2025")
        XCTAssertEqual(Words.day(nil, today: today), "Date inconnue")
        XCTAssertEqual(Words.day("n/a", today: today), "Date inconnue")
    }

    func testCountsAndConnection() {
        XCTAssertEqual(Words.count(1), "1 photo"); XCTAssertEqual(Words.count(3), "3 photos")
        XCTAssertEqual(Words.connection(.connected(host: "h", model: "Canon EOS RP")), "Connecté — Canon EOS RP")
        XCTAssertEqual(Words.connection(.connected(host: "h", model: nil)), "Connecté")
        XCTAssertEqual(Words.connection(.reconnecting(reason: "connexion perdue", attempt: 3)), "Reconnexion… (connexion perdue)")
        XCTAssertEqual(Words.connection(.connecting("GET /ccapi sur h")), "Connexion à l'appareil photo…")
        XCTAssertEqual(Words.connection(.idle), "Hors connexion")
    }

    func testSectionsGroupByDayNewestFirstUnknownLast() {
        let a = PhotoRecord.fromCard(path: "/d/A.JPG", size: 1, captureDate: "2026:12:05 10:00:00")
        let b = PhotoRecord.fromCard(path: "/d/B.MP4", size: 1, captureDate: "2026:12:06 09:00:00")
        let c = PhotoRecord.fromCard(path: "/d/C.JPG", size: 1, captureDate: "2026:12:06 11:00:00")
        let u = PhotoRecord.fromCard(path: "/d/U.JPG", size: nil, captureDate: nil)
        let s = GallerySection.build([a, b, c, u], today: today)
        XCTAssertEqual(s.map(\.title), ["Aujourd'hui", "Hier", "Date inconnue"])
        XCTAssertEqual(s[0].photos.map(\.name), ["C.JPG", "B.MP4"])
        XCTAssertEqual(s[0].subtitle, "1 photo · 1 vidéo")
        XCTAssertEqual(s[2].photos.map(\.name), ["U.JPG"])
    }
}
