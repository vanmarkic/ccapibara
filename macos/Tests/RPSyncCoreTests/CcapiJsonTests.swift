@testable import RPSyncCore
import XCTest

/// Rejoue les réponses réelles du EOS RP (docs/ccapi-samples/json).
final class CcapiJsonTests: XCTestCase {
    private func sample(_ name: String) throws -> Any {
        let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: repo.appendingPathComponent("docs/ccapi-samples/json/\(name)"))
        return try CcapiJson.parse(data)
    }

    func testDiscoveryAnnouncesContentsAndPolling() throws {
        let paths = CcapiJson.paths(try sample("ccapi.json"))
        XCTAssertTrue(paths.contains("/ccapi/ver100/contents"))
        XCTAssertTrue(paths.contains("/ccapi/ver100/event/polling"))
        XCTAssertFalse(paths.contains { $0.hasPrefix("http") }, "hôte et port retirés")
    }

    func testDirectoryListingKeepsOrderAndStripsHost() throws {
        let paths = CcapiJson.paths(try sample("contents-sd-100CANON.json"))
        XCTAssertEqual(paths.count, 41)
        XCTAssertEqual(paths.first, "/ccapi/ver100/contents/sd/100CANON/MVI_4737.MP4")
        XCTAssertEqual(paths.last, "/ccapi/ver100/contents/sd/100CANON/IMG_4777.JPG")
    }

    func testRelativePathsAreKeptAndDeduplicated() throws {
        let json = try CcapiJson.parse(Data(#"{"a":["/ccapi/x","/ccapi/x"],"b":{"c":"/other"}}"#.utf8))
        XCTAssertEqual(CcapiJson.paths(json), ["/ccapi/x"])
    }

    func testMediaDetectionIgnoresQuery() {
        XCTAssertTrue(CcapiJson.isMedia("/ccapi/ver100/contents/sd/100CANON/IMG_1.JPG"))
        XCTAssertTrue(CcapiJson.isMedia("/sd/MVI_1.mp4?kind=thumbnail"))
        XCTAssertTrue(CcapiJson.isMedia("/sd/IMG_1.CR3"))
        XCTAssertFalse(CcapiJson.isMedia("/ccapi/ver100/contents/sd/100CANON"))
    }

    func testFileInfoFields() throws {
        let jpg = try sample("file-info.json")
        XCTAssertEqual(CcapiJson.findInt(jpg, CcapiKeys.size), 3_372_215)
        XCTAssertEqual(CcapiJson.findString(jpg, CcapiKeys.date), "Sat, 05 Dec 2026 00:25:38 GMT")
        XCTAssertNil(CcapiJson.findInt(jpg, CcapiKeys.playtime), "null pour un JPG")

        let mp4 = try sample("ccapi_ver100_contents_sd_100CANON_MVI_4738.MP4_kind_info.json")
        XCTAssertEqual(CcapiJson.findInt(mp4, CcapiKeys.playtime), 3)
    }

    func testCountOnlyAtLeafDirectory() throws {
        let leaf = try sample("contents-kind-number.json")
        XCTAssertEqual(CcapiJson.findInt(leaf, CcapiKeys.contentsCount), 41)
        XCTAssertEqual(CcapiJson.findInt(leaf, CcapiKeys.pageCount), 1)

        let card = try sample("ccapi_ver100_contents_sd_kind_number.json")
        XCTAssertNil(CcapiJson.findInt(card, CcapiKeys.contentsCount), "niveau carte : simple listing")
    }

    func testModelName() throws {
        XCTAssertEqual(CcapiJson.findString(try sample("deviceinformation.json"), CcapiKeys.model), "Canon EOS RP")
    }

    func testNumericStringIsAccepted() throws {
        let json = try CcapiJson.parse(Data(#"{"filesize":"42"}"#.utf8))
        XCTAssertEqual(CcapiJson.findInt(json, CcapiKeys.size), 42)
    }
}
