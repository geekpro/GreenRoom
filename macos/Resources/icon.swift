// Draws the app icon: the crosshairs of the Android app on black. build.sh runs it together with Sources/App/Logo.swift
import AppKit

@main
enum Main {
    static func main() throws {
        let folder = URL(fileURLWithPath: CommandLine.arguments[1])
        for (points, scale) in [16, 32, 128, 256, 512].flatMap({ [($0, 1), ($0, 2)] }) {
            let side = points * scale
            let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: side, pixelsHigh: side, bitsPerSample: 8, samplesPerPixel: 4,
                                          hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
            NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: bitmap)
            NSGraphicsContext.current!.cgContext.scaleBy(x: CGFloat(side) / 1024, y: CGFloat(side) / 1024)
            /* The shape and margins that all Mac icons have */
            NSColor.black.setFill()
            NSBezierPath(roundedRect: NSRect(x: 100, y: 100, width: 824, height: 824), xRadius: 185, yRadius: 185).fill()
            Logo.draw(in: CGRect(x: 152, y: 152, width: 720, height: 720), color: NSColor(srgbRed: 0x39 / 255.0, green: 1, blue: 0x14 / 255.0, alpha: 1))
            NSGraphicsContext.current = nil
            try bitmap.representation(using: .png, properties: [:])!
                .write(to: folder.appendingPathComponent("icon_\(points)x\(points)\(scale == 2 ? "@2x" : "").png"))
        }
    }
}
