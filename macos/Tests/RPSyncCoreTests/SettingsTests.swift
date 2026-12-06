@testable import RPSyncCore
import XCTest

final class SettingsTests: XCTestCase {
    private var defaults: MemoryStore!

    override func setUp() { defaults = MemoryStore() }   // jamais les vraies préférences de la session

    func testDefaultsAndRoundTrip() {
        let store = SettingsStore(defaults: defaults)
        var s = store.load()
        XCTAssertEqual(s, AppSettings())
        XCTAssertEqual(s.cameraAddress, "192.168.0.244:8080"); XCTAssertEqual(s.mode, .manual); XCTAssertEqual(s.remoteRoot, "/Photos")
        s.cameraAddress = "10.0.0.5"; s.mode = .webdav; s.kdriveId = " 123456 "; s.kdriveEmail = "a@b.ch"; s.remoteRoot = "/Backup"
        store.save(s)
        let back = SettingsStore(defaults: defaults).load()
        XCTAssertEqual(back.kdriveId, "123456", "espaces retirés à l'enregistrement")
        XCTAssertEqual(back.mode, .webdav); XCTAssertEqual(back.cameraAddress, "10.0.0.5"); XCTAssertEqual(back.remoteRoot, "/Backup")
    }

    func testRemotePreviewAndDoubledFolderWarning() {
        var s = AppSettings()
        XCTAssertEqual(s.remotePreview(day: "2026-12-05"), "/Photos/EOS RP/2026/2026-12-05/")
        XCTAssertEqual(s.hints, [])
        s.remoteRoot = "/Photos/EOS RP/"
        XCTAssertEqual(s.remotePreview(day: "2026-12-05"), "/Photos/EOS RP/EOS RP/2026/2026-12-05/")
        XCTAssertEqual(s.hints, ["« EOS RP » est ajouté automatiquement : indiquez « /Photos » pour ranger les photos dans /Photos/EOS RP/…"])
        s.remoteRoot = ""
        XCTAssertEqual(s.remotePreview(day: "2026-12-05"), "/EOS RP/2026/2026-12-05/")
    }

    func testWebDavUrl() {
        var s = AppSettings()
        XCTAssertNil(s.webDavURL)
        s.kdriveId = "123456"
        XCTAssertEqual(s.webDavURL, URL(string: "https://123456.connect.kdrive.infomaniak.com"))
    }

    func testValidationInPlainWords() {
        var s = AppSettings()
        XCTAssertEqual(s.problems(hasPassword: false), [])
        s.cameraAddress = "  "
        XCTAssertEqual(s.problems(hasPassword: false), [], "vide = recherche automatique")
        s.cameraAddress = "host:abc"
        XCTAssertEqual(s.problems(hasPassword: false), ["L'adresse de l'appareil photo n'est pas valide (exemple : 192.168.1.10:8080), ou laissez vide pour la recherche automatique."])
        s = AppSettings(); s.mode = .webdav
        XCTAssertEqual(s.problems(hasPassword: false), [
            "Indiquez l'identifiant de votre kDrive (les chiffres dans l'adresse kdrive.infomaniak.com/app/drive/…).",
            "Indiquez l'adresse e-mail de votre compte Infomaniak.",
            "Indiquez un mot de passe d'application kDrive.",
        ])
        s.kdriveId = "12ab"; s.kdriveEmail = "pas-un-email"
        XCTAssertEqual(s.problems(hasPassword: true), [
            "L'identifiant kDrive ne contient que des chiffres.",
            "L'adresse e-mail n'est pas valide.",
        ])
        s.kdriveId = "123456"; s.kdriveEmail = "a@b.ch"
        XCTAssertEqual(s.problems(hasPassword: true), [])
    }

    func testKeychainRoundTrip() throws {
        let k = KeychainStore(service: "com.ccapibara.rpsync.tests.\(UUID())")
        defer { try? k.set(nil, for: .kdrivePassword) }
        do { try k.set("s3cret", for: .kdrivePassword) } catch {
            throw XCTSkip("Trousseau indisponible dans cet environnement : \(error)")
        }
        XCTAssertEqual(try k.get(.kdrivePassword), "s3cret")
        XCTAssertTrue(k.has(.kdrivePassword))
        try k.set("autre", for: .kdrivePassword)
        XCTAssertEqual(try k.get(.kdrivePassword), "autre")
        try k.set(nil, for: .kdrivePassword)
        XCTAssertNil(try k.get(.kdrivePassword)); XCTAssertFalse(k.has(.kdrivePassword))
    }
}
