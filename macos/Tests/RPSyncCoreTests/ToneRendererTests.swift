@testable import RPSyncCore
import ImageIO
import XCTest

final class ToneRendererTests: XCTestCase {
    private let original = StubCameraSample.binary("IMG_4739.JPG")
    private let display = StubCameraSample.binary("IMG_4739_display.jpg")

    private func props(_ d: Data) -> [String: Any] {
        let s = CGImageSourceCreateWithData(d as CFData, nil)!
        return CGImageSourceCopyPropertiesAtIndex(s, 0, nil) as! [String: Any]
    }

    func testPreviewPixelsAreArgb() throws {
        let px = try XCTUnwrap(ToneRenderer.pixels(display))
        XCTAssertEqual(px.count, px.width * px.height)
        XCTAssertGreaterThan(px.width, 100)
        XCTAssertTrue(px.argb.prefix(1000).allSatisfy { $0 >> 24 == 0xFF }, "JPEG opaque : alpha FF")
    }

    func testFullResolutionKeepsSizeExifAndAppliesTheCurve() throws {
        let lighter = AutoTone.analyze(try XCTUnwrap(ToneRenderer.pixels(display)).argb, AutoTone.Params(ev: 0.6))
        let out = try ToneRenderer.render(original, curve: lighter)
        let a = props(original), b = props(out)
        XCTAssertEqual(b[kCGImagePropertyPixelWidth as String] as? Int, a[kCGImagePropertyPixelWidth as String] as? Int)
        XCTAssertEqual(b[kCGImagePropertyPixelHeight as String] as? Int, a[kCGImagePropertyPixelHeight as String] as? Int)
        XCTAssertEqual(b[kCGImagePropertyOrientation as String] as? Int, a[kCGImagePropertyOrientation as String] as? Int)
        let ea = a[kCGImagePropertyExifDictionary as String] as? [String: Any], eb = b[kCGImagePropertyExifDictionary as String] as? [String: Any]
        XCTAssertEqual(eb?[kCGImagePropertyExifDateTimeOriginal as String] as? String, ea?[kCGImagePropertyExifDateTimeOriginal as String] as? String)
        XCTAssertNotNil(eb?[kCGImagePropertyExifDateTimeOriginal as String])
        let ta = a[kCGImagePropertyTIFFDictionary as String] as? [String: Any], tb = b[kCGImagePropertyTIFFDictionary as String] as? [String: Any]
        XCTAssertEqual(tb?[kCGImagePropertyTIFFModel as String] as? String, ta?[kCGImagePropertyTIFFModel as String] as? String)
        let before = AutoTone.meanLuma(try XCTUnwrap(ToneRenderer.pixels(original, maxSide: 600)).argb)
        let after = AutoTone.meanLuma(try XCTUnwrap(ToneRenderer.pixels(out, maxSide: 600)).argb)
        XCTAssertGreaterThan(after, before + 5, "\(before) → \(after)")
        XCTAssertNotNil(EmbeddedThumbnail.jpeg(in: out.prefix(65_536)), "vignette EXIF intégrée : l'onglet kDrive peut l'afficher")
    }

    func testDescriptionAndSoftwareAreWritten() throws {
        let out = try ToneRenderer.render(original, curve: AutoTone.analyze([0xFF80_8080]), description: "{\"rpsync\":1}")
        let tiff = props(out)[kCGImagePropertyTIFFDictionary as String] as? [String: Any]
        XCTAssertEqual(tiff?[kCGImagePropertyTIFFImageDescription as String] as? String, "{\"rpsync\":1}")
        XCTAssertEqual(tiff?[kCGImagePropertyTIFFSoftware as String] as? String, "RP Sync (Mac)")
        XCTAssertEqual(EditLabel.description(inPrefix: out.prefix(65_536)), "{\"rpsync\":1}", "lisible dans les 64 premiers Ko")
    }

    func testIdentityCurveChangesAlmostNothing() throws {
        let identity = AutoTone.Curve(lut: Array(0...255), black: 0, white: 255, gamma: 1)
        let out = try ToneRenderer.render(original, curve: identity)
        let before = AutoTone.meanLuma(try XCTUnwrap(ToneRenderer.pixels(original, maxSide: 600)).argb)
        let after = AutoTone.meanLuma(try XCTUnwrap(ToneRenderer.pixels(out, maxSide: 600)).argb)
        XCTAssertEqual(after, before, accuracy: 1.5)
    }

    func testArgbToImageKeepsChannelOrder() throws {
        let px: [UInt32] = [0xFFFF_0000, 0xFF00_FF00, 0xFF00_00FF, 0xFF10_2030]
        let cg = try XCTUnwrap(ToneRenderer.cgImage(argb: px, width: 2, height: 2))
        let png = NSMutableData()
        let d = CGImageDestinationCreateWithData(png, "public.png" as CFString, 1, nil)!
        CGImageDestinationAddImage(d, cg, nil); XCTAssertTrue(CGImageDestinationFinalize(d))
        XCTAssertEqual(try XCTUnwrap(ToneRenderer.pixels(png as Data)).argb, px)
    }

    func testNotAnImage() {
        XCTAssertThrowsError(try ToneRenderer.render(Data("pas une image".utf8), curve: AutoTone.analyze([0xFF80_8080])))
        XCTAssertNil(ToneRenderer.pixels(Data([1, 2, 3])))
    }
}
