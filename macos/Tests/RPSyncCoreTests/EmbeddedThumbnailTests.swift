@testable import RPSyncCore
import ImageIO
import XCTest

final class EmbeddedThumbnailTests: XCTestCase {
    private let sample = StubCameraSample.binary("IMG_4739.JPG")

    func testExtractsExifThumbnailFromFirst64KB() throws {
        let head = sample.prefix(65_536)
        let thumb = try XCTUnwrap(EmbeddedThumbnail.jpeg(in: head))
        XCTAssertEqual(thumb.prefix(2), Data([0xFF, 0xD8])); XCTAssertEqual(thumb.suffix(2), Data([0xFF, 0xD9]))
        let src = try XCTUnwrap(CGImageSourceCreateWithData(thumb as CFData, nil))
        let img = try XCTUnwrap(CGImageSourceCreateImageAtIndex(src, 0, nil))
        XCTAssertEqual(img.width, 160); XCTAssertLessThanOrEqual(img.height, 120)
    }

    func testNoThumbnailGivesNil() {
        XCTAssertNil(EmbeddedThumbnail.jpeg(in: Data([0xFF, 0xD8, 0xFF, 0xDB, 0x00, 0x04, 0x00, 0x00])))
        XCTAssertNil(EmbeddedThumbnail.jpeg(in: Data("pas un jpeg".utf8)))
        XCTAssertNil(EmbeddedThumbnail.jpeg(in: sample.prefix(20_000)), "vignette tronquée : rien plutôt qu'une image cassée")
    }
}

enum StubCameraSample {
    static func binary(_ name: String) -> Data {
        let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        return (try? Data(contentsOf: repo.appendingPathComponent("docs/ccapi-samples/binary/\(name)"))) ?? Data()
    }
}
