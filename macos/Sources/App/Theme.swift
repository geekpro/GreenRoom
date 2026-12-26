import AppKit

/// The colors of the Android app: light, dark
enum Theme {
    private static func color(_ light: Int, _ dark: Int) -> NSColor {
        func make(_ v: Int) -> NSColor {
            NSColor(srgbRed: CGFloat(v >> 16 & 255) / 255, green: CGFloat(v >> 8 & 255) / 255, blue: CGFloat(v & 255) / 255, alpha: 1)
        }
        let l = make(light), d = make(dark)
        return NSColor(name: nil) { $0.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua ? d : l }
    }

    static let primary = color(0x0B6B2E, 0x00FF41)
    static let onPrimary = color(0xFFFFFF, 0x000000)
    static let primaryContainer = color(0xBFE6CC, 0x003D14)
    static let onPrimaryContainer = color(0x0B3D1E, 0x7DFF9E)
    static let secondaryContainer = color(0xCDEBD7, 0x002E0F)
    static let onSecondaryContainer = color(0x0B3D1E, 0x5CFF85)
    static let error = color(0xB3261E, 0xFF6B5E)
    static let background = color(0xF3FAF4, 0x000000)
    static let text = color(0x0B3D1E, 0x5CFF85)
    static let secondaryText = color(0x3D6A4C, 0x2EDB5B)
    static let outline = color(0x5E9673, 0x1F8A3B)
    static let line = color(0xB9D9C4, 0x0F4720)
    static let card = color(0xE1F4E7, 0x051109)
    static let bar = color(0xD2EEDB, 0x0A1F10)
    static let raised = color(0xC6E5D0, 0x0D2614)
    static let message = color(0x0B3D1E, 0x5CFF85)
    static let onMessage = color(0xE1F4E7, 0x00210A)
    static let highlight = color(0xA9DFBB, 0x0F4D24)
    static let tabNotSelected = color(0x4F8563, 0x1F8A3B)
    static let notEncrypted = color(0xCC5200, 0xFF9800)
    static let disabled = color(0x7E8C82, 0x8C968C)
    static let logo = color(0x1B8A3F, 0x39FF14)
    static let segmentLit = color(0x0B6B2E, 0x0B7A29)
    static let segmentIdle = color(0x8DB79B, 0x2F5238)
    static let segmentNeon = color(0x35D46A, 0x00FF41)
    static let segmentOff = color(0xCFE6D7, 0x0D2614)

    /// Digits of the same width: numbers do not jump around on each update
    static func font(_ size: CGFloat, _ weight: NSFont.Weight = .regular) -> NSFont {
        .monospacedDigitSystemFont(ofSize: size, weight: weight)
    }
    static let sectionTitle = font(14, .medium)
    static let body = font(16)
}
