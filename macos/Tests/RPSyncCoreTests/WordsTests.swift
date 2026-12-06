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
        XCTAssertEqual(Words.connection(.connected(host: "192.168.1.10", model: "Canon EOS RP")), "Connecté — Canon EOS RP (192.168.1.10)")
        XCTAssertEqual(Words.connection(.connected(host: "192.168.1.10", model: nil)), "Connecté (192.168.1.10)")
        XCTAssertEqual(Words.connection(.reconnecting(reason: "connexion perdue", attempt: 3)), "Reconnexion… (connexion perdue)")
        XCTAssertEqual(Words.connection(.connecting("GET /ccapi sur h")), "Connexion à l'appareil photo…")
        XCTAssertEqual(Words.connection(.idle), "Hors connexion")
        XCTAssertEqual(Words.connection(.usb(model: "Canon EOS RP")), "Connecté en USB — Canon EOS RP")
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

final class ViewerNavigationTests: XCTestCase {
    func testStepInsideBoundsOnly() {
        XCTAssertEqual(ViewerNavigation.step(2, count: 5, by: 1), 3)
        XCTAssertEqual(ViewerNavigation.step(2, count: 5, by: -1), 1)
        XCTAssertNil(ViewerNavigation.step(0, count: 5, by: -1))
        XCTAssertNil(ViewerNavigation.step(4, count: 5, by: 1))
        XCTAssertNil(ViewerNavigation.step(0, count: 1, by: 1))
        XCTAssertNil(ViewerNavigation.step(0, count: 1, by: -1))
    }

    func testCapturedAndSizeLabels() {
        XCTAssertEqual(Words.captured("2026:12:04 14:32:10"), "Vendredi 4 décembre 2026 à 14:32")
        XCTAssertEqual(Words.captured("Sat, 05 Dec 2026 00:25:38 GMT"), "Samedi 5 décembre 2026 à 00:25")
        XCTAssertNil(Words.captured(nil))
        XCTAssertEqual(Words.size(850_000), "850 Ko")
        XCTAssertEqual(Words.size(6_260_000), "6,3 Mo")
        XCTAssertNil(Words.size(nil)); XCTAssertNil(Words.size(0))
    }
}

final class WhereWordsTests: XCTestCase {
    private func p(_ s: PhotoState, error: String? = nil) -> PhotoRecord {
        var r = PhotoRecord.fromCard(path: "/d/A.JPG", size: 1, captureDate: "2026:12:01 10:00:00")
        r.state = s; r.lastError = error; return r
    }

    func testWhereAnswersIsItSafe() {
        XCTAssertEqual(Words.where(p(.discovered), mode: .manual), "Seulement sur l'appareil photo")
        XCTAssertEqual(Words.where(p(.downloading), mode: .manual), "Copie depuis l'appareil photo en cours")
        XCTAssertEqual(Words.where(p(.downloaded), mode: .manual), "Sur ce Mac et l'appareil photo · pas de copie en ligne")
        XCTAssertEqual(Words.where(p(.downloaded), mode: .webdav), "Sur ce Mac · pas encore envoyée sur kDrive")
        XCTAssertEqual(Words.where(p(.uploading), mode: .webdav), "Sur ce Mac · envoi vers kDrive en cours")
        XCTAssertEqual(Words.where(p(.verified), mode: .webdav), "Sauvegardée sur kDrive (vérifiée) et sur l'appareil photo")
        XCTAssertEqual(Words.where(p(.verified), mode: .webdav, onMac: true), "Sauvegardée sur kDrive (vérifiée), sur ce Mac et sur l'appareil photo")
        var gone = p(.verified); gone.onCard = false
        XCTAssertEqual(Words.where(gone, mode: .webdav), "Sauvegardée sur kDrive (vérifiée)")
        XCTAssertEqual(Words.where(p(.failed, error: "Boîtier occupé (503)"), mode: .manual), "Problème : l'appareil photo était occupé")
    }

    func testErrorsInPlainWords() {
        XCTAssertEqual(Words.error("Fichier introuvable sur la carte (404)"), "le fichier n'est plus sur la carte")
        XCTAssertEqual(Words.error("Téléchargement incomplet : 1 / 2 o"), "le téléchargement a été interrompu")
        XCTAssertEqual(Words.error("Boîtier déconnecté"), "la connexion avec l'appareil photo a été perdue")
        XCTAssertEqual(Words.error("HTTP 507"), "kDrive est plein")
        XCTAssertEqual(Words.error("HTTP 401"), "kDrive a refusé l'identifiant ou le mot de passe")
        XCTAssertEqual(Words.error(nil), "erreur inconnue")
        XCTAssertEqual(Words.error("zut"), "erreur inattendue")
    }
}

final class BackupWordsTests: XCTestCase {
    func testSummaryLines() {
        XCTAssertEqual(Words.summary([.discovered: 3, .downloaded: 2, .uploading: 1, .verified: 5, .failed: 1]), [
            "3 photos seulement sur l'appareil photo",
            "3 photos sur ce Mac, pas encore sur kDrive",
            "5 photos sauvegardées sur kDrive (vérifiées)",
            "1 photo avec un problème",
        ])
        XCTAssertEqual(Words.summary([:]), ["Aucune photo pour l'instant"])
    }

    func testStatusLine() {
        XCTAssertEqual(Words.status(.idle), "Sauvegarde à jour")
        XCTAssertEqual(Words.status(BackupStatus(phase: .downloading, done: 2, total: 10, current: "IMG_1.JPG")),
                       "Copie depuis l'appareil photo : 3 sur 10 — IMG_1.JPG")
        XCTAssertEqual(Words.status(BackupStatus(phase: .uploading, done: 0, total: 1, current: "A.JPG")), "Envoi vers kDrive : 1 sur 1 — A.JPG")
        XCTAssertEqual(Words.status(BackupStatus(phase: .blocked("kDrive est plein"), done: 0, total: 1, current: nil)),
                       "Sauvegarde arrêtée : kDrive est plein")
    }
}
