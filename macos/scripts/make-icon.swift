// Dessine l'icône de l'app (« RP » en grand) et écrit Resources/AppIcon.icns.
// Usage : swift scripts/make-icon.swift   (depuis macos/)
import AppKit

func render(_ px: Int) -> Data {
    let s = CGFloat(px)
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: px, pixelsHigh: px, bitsPerSample: 8,
                               samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                               colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)

    // Gabarit macOS : carré arrondi de 824/1024 centré, ombre légère.
    let inset = s * 100 / 1024, side = s - 2 * inset
    let tile = NSRect(x: inset, y: inset, width: side, height: side)
    let path = NSBezierPath(roundedRect: tile, xRadius: side * 0.225, yRadius: side * 0.225)
    let shadow = NSShadow()
    shadow.shadowColor = NSColor.black.withAlphaComponent(0.35)
    shadow.shadowBlurRadius = s * 0.02; shadow.shadowOffset = NSSize(width: 0, height: -s * 0.008)
    NSGraphicsContext.saveGraphicsState(); shadow.set()
    NSColor.black.setFill(); path.fill()
    NSGraphicsContext.restoreGraphicsState()

    // Fond : rouge profond vers presque noir (boîtier + accent Canon, sans logo).
    NSGradient(colors: [NSColor(red: 0.86, green: 0.10, blue: 0.12, alpha: 1),
                        NSColor(red: 0.30, green: 0.03, blue: 0.05, alpha: 1)])!.draw(in: path, angle: -90)

    // « RP » en grand, blanc, gras arrondi, centré optiquement.
    let font = NSFont.systemFont(ofSize: side * 0.52, weight: .heavy)
    let rounded = font.fontDescriptor.withDesign(.rounded).flatMap { NSFont(descriptor: $0, size: font.pointSize) } ?? font
    let text = NSAttributedString(string: "RP", attributes: [
        .font: rounded, .foregroundColor: NSColor.white, .kern: -side * 0.01])
    let size = text.size()
    text.draw(at: NSPoint(x: tile.midX - size.width / 2, y: tile.midY - size.height / 2 + side * 0.03))

    // Fine flèche vers le haut sous le texte : la sauvegarde.
    let w = side * 0.16, y0 = tile.minY + side * 0.13
    let arrow = NSBezierPath()
    arrow.move(to: NSPoint(x: tile.midX - w / 2, y: y0)); arrow.line(to: NSPoint(x: tile.midX, y: y0 + w * 0.45))
    arrow.line(to: NSPoint(x: tile.midX + w / 2, y: y0))
    arrow.lineWidth = side * 0.028; arrow.lineCapStyle = .round; arrow.lineJoinStyle = .round
    NSColor.white.withAlphaComponent(0.85).setStroke(); arrow.stroke()

    NSGraphicsContext.restoreGraphicsState()
    return rep.representation(using: .png, properties: [:])!
}

let fm = FileManager.default
let set = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("AppIcon-\(UUID()).iconset")
try fm.createDirectory(at: set, withIntermediateDirectories: true)
for base in [16, 32, 128, 256, 512] {
    try render(base).write(to: set.appendingPathComponent("icon_\(base)x\(base).png"))
    try render(base * 2).write(to: set.appendingPathComponent("icon_\(base)x\(base)@2x.png"))
}
let out = URL(fileURLWithPath: "Resources/AppIcon.icns")
let p = Process()
p.executableURL = URL(fileURLWithPath: "/usr/bin/iconutil")
p.arguments = ["-c", "icns", set.path, "-o", out.path]
try p.run(); p.waitUntilExit()
try? fm.removeItem(at: set)
try render(1024).write(to: URL(fileURLWithPath: "Resources/AppIcon-1024.png"))
print(p.terminationStatus == 0 ? "OK : \(out.path)" : "iconutil a échoué")
