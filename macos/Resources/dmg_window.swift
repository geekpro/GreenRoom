// Draws the background of the disk image's window. build.sh runs it. The icons are placed by dmg_layout.py
import AppKit

@main
enum Main {
    static let size = NSSize(width: 640, height: 480)

    static func main() throws {
        let folder = URL(fileURLWithPath: CommandLine.arguments[1])
        for scale in [1, 2] {
            let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(size.width) * scale, pixelsHigh: Int(size.height) * scale,
                                          bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                                          colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
            bitmap.size = size
            NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: bitmap)
            draw()
            NSGraphicsContext.current = nil
            try bitmap.representation(using: .png, properties: [:])!.write(to: folder.appendingPathComponent("background\(scale).png"))
        }
    }

    static func draw() {
        let dark = NSColor(srgbRed: 0.06, green: 0.24, blue: 0.10, alpha: 1)
        /* Finder writes the names in black or white, depending on the Mac. Both can be read on this green */
        NSColor(srgbRed: 0.36, green: 0.60, blue: 0.40, alpha: 1).setFill()
        NSRect(origin: .zero, size: size).fill()

        text("Drag GreenRoom onto Applications", y: 412, size: 22, weight: .semibold, color: dark)

        let arrow = NSBezierPath()
        arrow.move(to: NSPoint(x: 282, y: 292)); arrow.line(to: NSPoint(x: 356, y: 292))
        arrow.move(to: NSPoint(x: 332, y: 316)); arrow.line(to: NSPoint(x: 358, y: 292)); arrow.line(to: NSPoint(x: 332, y: 268))
        arrow.lineWidth = 8
        arrow.lineCapStyle = .round
        arrow.lineJoinStyle = .round
        dark.setStroke()
        arrow.stroke()

        /* Above the bars that Finder shows at the bottom on some Macs */
        text("If macOS blocks the first start: open System Settings, then Privacy & Security,", y: 108, size: 13, weight: .medium, color: dark)
        text("scroll down to GreenRoom and click Open Anyway.", y: 88, size: 13, weight: .medium, color: dark)
    }

    static func text(_ string: String, y: CGFloat, size: CGFloat, weight: NSFont.Weight, color: NSColor) {
        let line = NSAttributedString(string: string, attributes: [.font: NSFont.systemFont(ofSize: size, weight: weight), .foregroundColor: color])
        line.draw(at: NSPoint(x: (Self.size.width - line.size().width) / 2, y: y))
    }
}
