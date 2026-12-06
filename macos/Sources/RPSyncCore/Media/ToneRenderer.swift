import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Décodage en pixels ARGB (pour `AutoTone.analyze`) et rendu pleine résolution d'un JPEG avec une courbe :
/// même LUT sur R, V, B, JPEG qualité 92, métadonnées (EXIF, TIFF, GPS, orientation) recopiées, vignette intégrée.
public enum ToneRenderer {
    public struct Pixels { public let argb: [UInt32], width: Int, height: Int; public var count: Int { argb.count } }
    public struct Failure: Error, CustomStringConvertible { public let description: String }

    /// Pixels ARGB, réduits à `maxSide` (côté le plus long) si donné ; nil si ce n'est pas une image.
    public static func pixels(_ data: Data, maxSide: Int? = nil) -> Pixels? {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let image: CGImage?
        if let m = maxSide {
            image = CGImageSourceCreateThumbnailAtIndex(src, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                                                 kCGImageSourceThumbnailMaxPixelSize: m] as CFDictionary)
        } else {
            image = CGImageSourceCreateImageAtIndex(src, 0, nil)
        }
        guard let img = image, var rgba = rgbaBytes(img) else { return nil }
        let n = img.width * img.height
        let argb = rgba.withUnsafeMutableBufferPointer { b in
            (0..<n).map { i -> UInt32 in
                let o = i * 4
                return UInt32(b[o + 3]) << 24 | UInt32(b[o]) << 16 | UInt32(b[o + 1]) << 8 | UInt32(b[o + 2])
            }
        }
        return Pixels(argb: argb, width: img.width, height: img.height)
    }

    /// Applique `curve` à l'image pleine résolution et renvoie un nouveau JPEG ; l'original n'est pas touché.
    /// `description` : EXIF `ImageDescription` (libellé et réglages, lu par Android) ; `Software` = « RP Sync (Mac) ».
    public static func render(_ jpeg: Data, curve: AutoTone.Curve, quality: Double = 0.92, description: String? = nil) throws -> Data {
        guard let src = CGImageSourceCreateWithData(jpeg as CFData, nil), let img = CGImageSourceCreateImageAtIndex(src, 0, nil),
              var bytes = rgbaBytes(img) else { throw Failure(description: "image illisible") }
        let lut = curve.lut.map(UInt8.init)
        bytes.withUnsafeMutableBufferPointer { b in
            var o = 0
            while o < b.count { b[o] = lut[Int(b[o])]; b[o + 1] = lut[Int(b[o + 1])]; b[o + 2] = lut[Int(b[o + 2])]; o += 4 }
        }
        let space = img.colorSpace?.model == .rgb ? img.colorSpace! : CGColorSpace(name: CGColorSpace.sRGB)!
        guard let provider = CGDataProvider(data: Data(bytes) as CFData),
              let outImage = CGImage(width: img.width, height: img.height, bitsPerComponent: 8, bitsPerPixel: 32,
                                     bytesPerRow: img.width * 4, space: space,
                                     bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
                                     provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent)
        else { throw Failure(description: "rendu impossible") }
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil)
        else { throw Failure(description: "encodage JPEG impossible") }
        var meta = (CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any]) ?? [:]
        meta[kCGImageDestinationLossyCompressionQuality] = quality
        meta[kCGImageDestinationEmbedThumbnail] = true
        meta[kCGImagePropertyPixelWidth] = nil; meta[kCGImagePropertyPixelHeight] = nil
        var tiff = (meta[kCGImagePropertyTIFFDictionary] as? [CFString: Any]) ?? [:]
        tiff[kCGImagePropertyTIFFSoftware] = "RP Sync (Mac)"
        if let description { tiff[kCGImagePropertyTIFFImageDescription] = description }
        meta[kCGImagePropertyTIFFDictionary] = tiff
        CGImageDestinationAddImage(dest, outImage, meta as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { throw Failure(description: "encodage JPEG impossible") }
        return out as Data
    }

    /// Pixels ARGB → image sRGB (affichage de l'aperçu retouché).
    public static func cgImage(argb: [UInt32], width w: Int, height h: Int) -> CGImage? {
        let data = argb.withUnsafeBufferPointer { Data(buffer: $0) }
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(width: w, height: h, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: w * 4,
                       space: CGColorSpace(name: CGColorSpace.sRGB)!,
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue),
                       provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    /// Octets R, V, B, A (8 bits) dans l'espace couleur de l'image (pas de conversion : mêmes valeurs qu'Android).
    private static func rgbaBytes(_ img: CGImage) -> [UInt8]? {
        let w = img.width, h = img.height
        guard w > 0, h > 0 else { return nil }
        let space = img.colorSpace?.model == .rgb ? img.colorSpace! : CGColorSpace(name: CGColorSpace.sRGB)!
        var buf = [UInt8](repeating: 0, count: w * h * 4)
        let ok = buf.withUnsafeMutableBytes { p -> Bool in
            guard let ctx = CGContext(data: p.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: space,
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            ctx.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        return ok ? buf : nil
    }
}
