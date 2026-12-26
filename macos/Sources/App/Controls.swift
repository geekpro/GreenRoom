import AppKit

class FlippedView: NSView {
    override var isFlipped: Bool { true }
}

/// A colored area. Its colors follow the UI mode by themselves
class Panel: FlippedView {
    var fill: NSColor? { didSet { if fill != oldValue { needsDisplay = true } } }
    var border: NSColor? { didSet { needsDisplay = true } }
    var radius: CGFloat = 0 { didSet { needsDisplay = true } }
    /// Clicks don't reach what is underneath
    var blocksClicks = false

    init(_ fill: NSColor? = nil, radius: CGFloat = 0, border: NSColor? = nil) {
        super.init(frame: .zero)
        wantsLayer = true
        self.fill = fill
        self.radius = radius
        self.border = border
    }

    required init?(coder: NSCoder) { fatalError() }

    override var wantsUpdateLayer: Bool { true }

    override func updateLayer() {
        effectiveAppearance.performAsCurrentDrawingAppearance {
            layer?.backgroundColor = fill?.cgColor
            layer?.borderColor = border?.cgColor
        }
        layer?.borderWidth = border == nil ? 0 : 1
        layer?.cornerRadius = radius
    }

    override func mouseDown(with event: NSEvent) { if !blocksClicks { super.mouseDown(with: event) } }
}

final class Label: NSTextField {
    convenience init(_ text: String, _ font: NSFont = Theme.body, _ color: NSColor = Theme.text, lines: Int = 1) {
        self.init(labelWithString: text)
        self.font = font
        textColor = color
        maximumNumberOfLines = lines
        lineBreakMode = lines == 1 ? .byTruncatingTail : .byWordWrapping
        cell?.truncatesLastVisibleLine = true
        if lines != 1 { setContentCompressionResistancePriority(.defaultLow, for: .horizontal) }
    }

    /// Setting a text measures and draws it again, even if it is the same
    func set(_ text: String) { if stringValue != text { stringValue = text } }
    func set(_ color: NSColor) { if textColor != color { textColor = color } }

    /// Without this a click on a label wouldn't reach the row
    override func hitTest(_ point: NSPoint) -> NSView? { isSelectable ? super.hitTest(point) : nil }
}

/// Common parts of all buttons
class BaseButton: NSButton {
    var action_: () -> Void = {}
    private var hovering = false

    init() {
        super.init(frame: .zero)
        isBordered = false
        title = ""
        target = self
        action = #selector(clicked)
        focusRingType = .exterior
        setButtonType(.momentaryChange)
    }

    required init?(coder: NSCoder) { fatalError() }

    override var isFlipped: Bool { true }
    @objc func clicked() { action_() }
    var isHovering: Bool { hovering && isEnabled }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        trackingAreas.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(rect: .zero, options: [.mouseEnteredAndExited, .activeInKeyWindow, .inVisibleRect], owner: self))
    }

    override func mouseEntered(with event: NSEvent) { hovering = true; needsDisplay = true }
    override func mouseExited(with event: NSEvent) { hovering = false; needsDisplay = true }
    override func highlight(_ flag: Bool) { super.highlight(flag); needsDisplay = true }

    func fill(_ rect: CGRect, radius: CGFloat, _ color: NSColor) {
        color.setFill()
        NSBezierPath(roundedRect: rect, xRadius: radius, yRadius: radius).fill()
    }

    func describe(_ text: String) {
        if accessibilityLabel() != text {
            setAccessibilityLabel(text)
            toolTip = text
        }
    }
}

/// Only a picture
final class IconView: FlippedView {
    var icon = "" { didSet { if icon != oldValue { needsDisplay = true } } }
    override func draw(_ dirtyRect: NSRect) { if !icon.isEmpty { Icon.named(icon).draw(in: bounds, color: Theme.primary) } }
    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

final class IconButton: BaseButton {
    var icon: String { didSet { if icon != oldValue { needsDisplay = true } } }
    var iconSize: CGFloat
    var color = Theme.primary
    /// With a round background
    var isTonal = false { didSet { if isTonal != oldValue { needsDisplay = true } } }
    var corner: CGFloat?
    var tone = Theme.secondaryContainer

    init(_ icon: String, _ description: String, iconSize: CGFloat = 24, action: @escaping () -> Void = {}) {
        self.icon = icon
        self.iconSize = iconSize
        super.init()
        action_ = action
        describe(description)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func draw(_ dirtyRect: NSRect) {
        let side = min(bounds.width, bounds.height)
        let area = CGRect(x: bounds.midX - side / 2, y: bounds.midY - side / 2, width: side, height: side)
        let radius = corner ?? side / 2
        if isTonal { fill(area, radius: radius, tone) }
        if isHighlighted || isHovering {
            fill(isTonal ? area : area.insetBy(dx: 4, dy: 4), radius: radius, color.withAlphaComponent(isHighlighted ? 0.25 : 0.12))
        }
        Icon.named(icon).draw(in: CGRect(x: bounds.midX - iconSize / 2, y: bounds.midY - iconSize / 2, width: iconSize, height: iconSize),
                              color: isEnabled ? color : Theme.disabled)
    }

    override var focusRingMaskBounds: NSRect { bounds.insetBy(dx: 4, dy: 4) }
    override func drawFocusRingMask() {
        NSBezierPath(roundedRect: bounds.insetBy(dx: 4, dy: 4), xRadius: corner ?? bounds.width / 2, yRadius: corner ?? bounds.width / 2).fill()
    }
}

/// The box of Android, optionally with a text next to it
final class CheckBox: BaseButton {
    var text = "" { didSet { setAccessibilityLabel(text); invalidateIntrinsicContentSize(); needsDisplay = true } }
    var font_ = Theme.font(16, .medium)
    var color = Theme.primary
    var textColor = Theme.primary
    /// From the left edge to the middle of the box
    var boxCenter: CGFloat = 24
    var onChange: (Bool) -> Void = { _ in }

    init(_ text: String = "") {
        super.init()
        setButtonType(.switch)
        title = ""
        self.text = text
        setAccessibilityLabel(text)
    }

    required init?(coder: NSCoder) { fatalError() }

    func set(_ new: NSControl.StateValue) {
        if state == new { return }
        /* Otherwise a click on an empty box would lead to the middle state. From there it leads to on */
        allowsMixedState = new == .mixed
        state = new
        needsDisplay = true
    }

    override func clicked() {
        allowsMixedState = false
        needsDisplay = true
        onChange(state != .off)
    }

    private var attributes: [NSAttributedString.Key: Any] {
        [.font: font_, .foregroundColor: isEnabled ? textColor : Theme.disabled]
    }

    override var intrinsicContentSize: NSSize {
        text.isEmpty ? NSSize(width: 48, height: 40)
            : NSSize(width: boxCenter + 18 + ceil((text as NSString).size(withAttributes: attributes).width) + 6, height: 40)
    }

    override func draw(_ dirtyRect: NSRect) {
        let tint = isEnabled ? color : Theme.disabled
        let box = CGRect(x: boxCenter - 9, y: bounds.midY - 9, width: 18, height: 18)
        if isHovering || isHighlighted {
            fill(box.insetBy(dx: -8, dy: -8), radius: 17, tint.withAlphaComponent(isHighlighted ? 0.25 : 0.12))
        }
        if state == .off {
            tint.setStroke()
            let frame = NSBezierPath(roundedRect: box.insetBy(dx: 1, dy: 1), xRadius: 2, yRadius: 2)
            frame.lineWidth = 2
            frame.stroke()
        } else {
            fill(box, radius: 2, tint)
            let mark = NSBezierPath()
            if state == .on {
                mark.move(to: CGPoint(x: box.minX + 4, y: box.midY + 0.5))
                mark.line(to: CGPoint(x: box.minX + 7.5, y: box.midY + 4))
                mark.line(to: CGPoint(x: box.minX + 14, y: box.midY - 3.5))
            } else {
                mark.move(to: CGPoint(x: box.minX + 4, y: box.midY))
                mark.line(to: CGPoint(x: box.maxX - 4, y: box.midY))
            }
            mark.lineWidth = 2
            Theme.onPrimary.setStroke()
            mark.stroke()
        }
        if !text.isEmpty {
            let size = (text as NSString).size(withAttributes: attributes)
            (text as NSString).draw(at: CGPoint(x: boxCenter + 18, y: bounds.midY - size.height / 2), withAttributes: attributes)
        }
    }

    override var focusRingMaskBounds: NSRect { CGRect(x: boxCenter - 9, y: bounds.midY - 9, width: 18, height: 18) }
    override func drawFocusRingMask() { NSBezierPath(roundedRect: focusRingMaskBounds, xRadius: 3, yRadius: 3).fill() }
}

/// The switch of Android
final class Switch: BaseButton {
    var onChange: (Bool) -> Void = { _ in }

    init(_ description: String) {
        super.init()
        setButtonType(.switch)
        title = ""
        setAccessibilityLabel(description)
        setAccessibilityRole(.checkBox)
        setAccessibilitySubrole(.switch)
    }

    required init?(coder: NSCoder) { fatalError() }

    var isOn: Bool {
        get { state == .on }
        set { if isOn != newValue { state = newValue ? .on : .off; needsDisplay = true } }
    }

    override func clicked() { onChange(isOn) }
    override var intrinsicContentSize: NSSize { NSSize(width: 52, height: 32) }

    override func draw(_ dirtyRect: NSRect) {
        let track = CGRect(x: bounds.maxX - 52, y: bounds.midY - 16, width: 52, height: 32)
        if isOn {
            fill(track, radius: 16, Theme.primary)
            fill(CGRect(x: track.maxX - 28, y: track.minY + 4, width: 24, height: 24), radius: 12, Theme.onPrimary)
        } else {
            fill(track, radius: 16, Theme.raised)
            Theme.outline.setStroke()
            let frame = NSBezierPath(roundedRect: track.insetBy(dx: 1, dy: 1), xRadius: 15, yRadius: 15)
            frame.lineWidth = 2
            frame.stroke()
            fill(CGRect(x: track.minX + 8, y: track.minY + 8, width: 16, height: 16), radius: 8, Theme.outline)
        }
    }

    override var focusRingMaskBounds: NSRect { CGRect(x: bounds.maxX - 52, y: bounds.midY - 16, width: 52, height: 32) }
    override func drawFocusRingMask() { NSBezierPath(roundedRect: focusRingMaskBounds, xRadius: 16, yRadius: 16).fill() }
}

final class TextButton: BaseButton {
    enum Look { case plain, outlined, filled, link }
    var text: String { didSet { if text != oldValue { setAccessibilityLabel(text); invalidateIntrinsicContentSize(); needsDisplay = true } } }
    private let look: Look
    private let textFont: NSFont

    init(_ text: String, _ look: Look = .plain, size: CGFloat = 14, action: @escaping () -> Void = {}) {
        self.text = text
        self.look = look
        textFont = Theme.font(size, look == .link ? .regular : .medium)
        super.init()
        action_ = action
        setAccessibilityLabel(text)
        setContentHuggingPriority(.required, for: .horizontal)
    }

    required init?(coder: NSCoder) { fatalError() }

    private var attributes: [NSAttributedString.Key: Any] {
        var a: [NSAttributedString.Key: Any] = [.font: textFont,
            .foregroundColor: !isEnabled ? Theme.disabled : look == .filled ? Theme.onPrimary : Theme.primary]
        if look == .link { a[.underlineStyle] = NSUnderlineStyle.single.rawValue }
        return a
    }

    override var intrinsicContentSize: NSSize {
        let size = (text as NSString).size(withAttributes: attributes)
        return look == .link ? NSSize(width: ceil(size.width), height: ceil(size.height) + 4)
            : NSSize(width: ceil(size.width) + (look == .plain ? 24 : 48), height: 40)
    }

    override func draw(_ dirtyRect: NSRect) {
        let area = bounds.insetBy(dx: 0.5, dy: 0.5)
        if look == .filled { fill(area, radius: area.height / 2, isEnabled ? Theme.primary : Theme.raised) }
        if look != .link && (isHovering || isHighlighted) {
            fill(area, radius: area.height / 2, (look == .filled ? Theme.onPrimary : Theme.primary).withAlphaComponent(isHighlighted ? 0.25 : 0.12))
        }
        if look == .outlined {
            Theme.outline.setStroke()
            NSBezierPath(roundedRect: area, xRadius: area.height / 2, yRadius: area.height / 2).stroke()
        }
        let size = (text as NSString).size(withAttributes: attributes)
        (text as NSString).draw(at: CGPoint(x: look == .link ? 0 : bounds.midX - size.width / 2, y: bounds.midY - size.height / 2),
                                withAttributes: attributes)
    }

    override func resetCursorRects() { if look == .link { addCursorRect(bounds, cursor: .pointingHand) } }
    override func drawFocusRingMask() { NSBezierPath(roundedRect: bounds, xRadius: look == .link ? 3 : 20, yRadius: look == .link ? 3 : 20).fill() }
    override var focusRingMaskBounds: NSRect { bounds }
}

/// Redraws what moves, about 8 times per second. Only views that were just drawn take part, so hidden, scrolled
/// away or minimized ones cost nothing
final class Ticker {
    static let progress = Ticker(0.125), wheel = Ticker(0.1)
    private let interval: Double
    private let views = NSHashTable<NSView>.weakObjects()
    private var timer: Timer?

    private init(_ interval: Double) {
        self.interval = interval
        NotificationCenter.default.addObserver(forName: NSWindow.didChangeOcclusionStateNotification, object: nil, queue: .main) { [weak self] _ in
            self?.tick()
        }
    }

    static var isAnimationAllowed: Bool { !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion }

    /// The same rhythm in all tiles
    var frame: Int { Int(ProcessInfo.processInfo.systemUptime / interval) }

    /// Called while drawing
    func drawAgain(_ view: NSView) {
        views.add(view)
        guard timer == nil else { return }
        let timer = Timer(timeInterval: interval, repeats: false) { [weak self] _ in
            self?.timer = nil
            self?.tick()
        }
        timer.tolerance = interval / 10
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    private func tick() {
        for view in views.allObjects {
            guard let window = view.window else { views.remove(view); continue }
            /* It waits here until the window can be seen again */
            guard window.occlusionState.contains(.visible) else { continue }
            views.remove(view)
            view.needsDisplay = true
        }
    }
}

/// The progress bar
final class SegmentedProgressView: FlippedView {
    enum Mode {
        /// Paused, queued or stalled: darker, and nothing moves
        case idle
        /// On, but nothing arrives at the moment: nothing moves
        case waiting
        /// Data arrives
        case active
        /// Working, but it isn't known how far
        case searching
        case complete
    }

    private static let pulse = 4
    private var mode = Mode.idle
    private var progress = 0.0

    override init(frame: NSRect) {
        super.init(frame: frame)
        wantsLayer = true
        layerContentsRedrawPolicy = .onSetNeedsDisplay
        setAccessibilityElement(false)
    }

    required init?(coder: NSCoder) { fatalError() }

    func set(_ mode: Mode, _ progress: Double) {
        let value = max(0, min(1, progress))
        if self.mode == mode && self.progress == value { return }
        self.mode = mode
        self.progress = value
        needsDisplay = true
    }

    override func setFrameSize(_ size: NSSize) {
        let changed = size != frame.size
        super.setFrameSize(size)
        if changed { needsDisplay = true }
    }

    static func litSegments(_ count: Int, _ progress: Double, _ complete: Bool) -> Int {
        complete ? count : max(0, min(count - 1, Int(progress * Double(count))))
    }

    override func draw(_ dirtyRect: NSRect) {
        let gap: CGFloat = 2.5
        let count = max(2, Int((bounds.width + gap) / 10))
        /* Spread the rest of the width, so that the bar always ends at the edge */
        let step = (bounds.width + gap) / CGFloat(count)
        let lit = Self.litSegments(count, progress, mode == .complete)
        let animate = (mode == .active || mode == .searching) && Ticker.isAnimationAllowed
        let frame = Ticker.progress.frame
        let range = mode == .searching ? count : lit
        let head = frame % (range + Self.pulse * 3)
        let isFlash = frame % 4 < 2
        let scale = window?.backingScaleFactor ?? 2
        for i in 0..<count {
            let isPulse = animate && i <= head && i > head - Self.pulse
            let color: NSColor
            if mode == .searching { color = isPulse ? Theme.segmentNeon : Theme.segmentOff }
            else if i > lit || (i == lit && !(mode == .active && animate && isFlash)) { color = Theme.segmentOff }
            else if i == lit { color = Theme.segmentNeon /* The leading end */ }
            else if mode == .idle { color = Theme.segmentIdle }
            else { color = isPulse ? Theme.segmentNeon : Theme.segmentLit }
            color.setFill()
            let left = (CGFloat(i) * step * scale).rounded() / scale, right = ((CGFloat(i + 1) * step - gap) * scale).rounded() / scale
            CGRect(x: left, y: 0, width: right - left, height: bounds.height).fill()
        }
        if animate { Ticker.progress.drawAgain(self) }
    }
}

/// Only where something is really loading
final class DaisyWheelView: FlippedView {
    override var intrinsicContentSize: NSSize { NSSize(width: 48, height: 48) }

    override func draw(_ dirtyRect: NSRect) {
        guard let context = NSGraphicsContext.current?.cgContext else { return }
        let radius = min(bounds.width, bounds.height) / 2
        context.setLineWidth(radius * 0.17)
        context.setLineCap(.round)
        let head = Ticker.wheel.frame % 12
        for i in 0..<12 {
            context.saveGState()
            context.setStrokeColor(Theme.primary.withAlphaComponent(CGFloat(max(40, 255 - (head - i + 12) % 12 * 24)) / 255).cgColor)
            context.translateBy(x: bounds.midX, y: bounds.midY)
            context.rotate(by: CGFloat(i) * .pi / 6)
            context.strokeLineSegments(between: [CGPoint(x: 0, y: -radius * 0.5), CGPoint(x: 0, y: -radius * 0.9)])
            context.restoreGState()
        }
        if Ticker.isAnimationAllowed { Ticker.wheel.drawAgain(self) }
    }
}

/// What a list shows while it's empty
final class Placeholder: FlippedView {
    private let label = Label("", Theme.body, Theme.secondaryText, lines: 3)
    private let icon: String?

    init(icon: String? = nil) {
        self.icon = icon
        super.init(frame: .zero)
        label.alignment = .center
        addSubview(label)
    }

    required init?(coder: NSCoder) { fatalError() }
    func set(_ text: String) { label.set(text) }

    override func layout() {
        super.layout()
        label.frame = CGRect(x: 16, y: bounds.midY + 40, width: max(0, bounds.width - 32), height: 64)
    }

    override func draw(_ dirtyRect: NSRect) {
        let area = CGRect(x: bounds.midX - 32, y: bounds.midY - 40, width: 64, height: 64)
        if let icon { Icon.named(icon).draw(in: area, color: Theme.secondaryText) } else { Logo.draw(in: area, color: Theme.logo) }
    }

    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

/// A menu entry with a closure
final class MenuItem: NSMenuItem {
    private let run: () -> Void

    init(_ title: String, enabled: Bool = true, checked: Bool = false, icon: String? = nil, action: @escaping () -> Void) {
        run = action
        super.init(title: title, action: #selector(clicked), keyEquivalent: "")
        target = self
        isEnabled = enabled
        state = checked ? .on : .off
        if let icon { image = Icon.image(icon, 18) }
    }

    required init(coder: NSCoder) { fatalError() }
    @objc private func clicked() { run() }
}

extension NSMenu {
    convenience init(_ items: [NSMenuItem]) {
        self.init()
        autoenablesItems = false
        self.items = items
    }
}
