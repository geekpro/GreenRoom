import AppKit

/// An icon of the Android app, drawn as a shape so that it's sharp in every size and color
struct Icon {
    private static var cache: [String: Icon] = [:]
    private let size: CGFloat
    private let path: CGPath

    static func named(_ name: String) -> Icon {
        if let icon = cache[name] { return icon }
        let (size, shape) = IconShapes.all[name]!
        let icon = Icon(size: size, path: parse(shape))
        cache[name] = icon
        return icon
    }

    /// Only in flipped views
    func draw(in rect: CGRect, color: NSColor) {
        guard let context = NSGraphicsContext.current?.cgContext else { return }
        context.saveGState()
        context.translateBy(x: rect.minX, y: rect.minY)
        context.scaleBy(x: rect.width / size, y: rect.height / size)
        context.addPath(path)
        context.setFillColor(color.cgColor)
        context.fillPath()
        context.restoreGState()
    }

    static func image(_ name: String, _ side: CGFloat, _ color: NSColor? = nil) -> NSImage {
        let image = NSImage(size: NSSize(width: side, height: side), flipped: true) { rect in
            named(name).draw(in: rect, color: color ?? .black)
            return true
        }
        image.isTemplate = color == nil
        return image
    }

    private static func parse(_ text: String) -> CGPath {
        let path = CGMutablePath()
        let scanner = Scanner(string: text)
        scanner.charactersToBeSkipped = CharacterSet(charactersIn: " ,\n")
        var command: Character = "M", current = CGPoint.zero, control = CGPoint.zero, start = CGPoint.zero
        func number() -> CGFloat { CGFloat(scanner.scanDouble() ?? 0) }
        while !scanner.isAtEnd {
            if let c = scanner.string[scanner.currentIndex...].first(where: { !" ,\n".contains($0) }), c.isLetter {
                command = scanner.scanCharacter()!
            }
            let relative = command.isLowercase
            func point() -> CGPoint {
                let x = number(), y = number()
                return relative ? CGPoint(x: current.x + x, y: current.y + y) : CGPoint(x: x, y: y)
            }
            let before = control
            switch command.uppercased() {
            case "M":
                current = point()
                start = current
                path.move(to: current)
                command = relative ? "l" : "L"
            case "L":
                current = point()
                path.addLine(to: current)
            case "H":
                current.x = number() + (relative ? current.x : 0)
                path.addLine(to: current)
            case "V":
                current.y = number() + (relative ? current.y : 0)
                path.addLine(to: current)
            case "Q", "T":
                control = command.uppercased() == "Q" ? point()
                    : CGPoint(x: 2 * current.x - before.x, y: 2 * current.y - before.y)
                let end = point()
                path.addQuadCurve(to: end, control: control)
                current = end
                continue
            case "C", "S":
                let first = command.uppercased() == "C" ? point()
                    : CGPoint(x: 2 * current.x - before.x, y: 2 * current.y - before.y)
                control = point()
                let end = point()
                path.addCurve(to: end, control1: first, control2: control)
                current = end
                continue
            case "Z":
                path.closeSubpath()
                current = start
            default:
                return path
            }
            control = current
        }
        return path
    }
}
