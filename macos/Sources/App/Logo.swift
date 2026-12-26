import AppKit

/// The crosshairs
enum Logo {
    /// The drawing area is 72 wide
    static func draw(in rect: CGRect, color: NSColor) {
        guard let context = NSGraphicsContext.current?.cgContext else { return }
        context.saveGState()
        context.translateBy(x: rect.minX, y: rect.minY)
        context.scaleBy(x: rect.width / 72, y: rect.height / 72)
        context.setStrokeColor(color.cgColor)
        context.setFillColor(color.cgColor)
        context.setLineWidth(5)
        context.strokeEllipse(in: CGRect(x: 6.5, y: 6.5, width: 59, height: 59))
        context.setLineWidth(1.7)
        context.strokeLineSegments(between: [CGPoint(x: 16, y: 36), CGPoint(x: 56, y: 36), CGPoint(x: 36, y: 16), CGPoint(x: 36, y: 56)])
        context.translateBy(x: 36, y: 36)
        for _ in 0..<4 {
            context.addLines(between: [CGPoint(x: 29, y: 2.5), CGPoint(x: 14.5, y: 2.5), CGPoint(x: 10.75, y: 0),
                                       CGPoint(x: 14.5, y: -2.5), CGPoint(x: 29, y: -2.5)])
            context.fillPath()
            context.rotate(by: .pi / 2)
        }
        context.restoreGState()
    }
}
