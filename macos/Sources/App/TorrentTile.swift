import AppKit
import Engine

/// Sizes of the three kinds of tiles
struct TileMetrics {
    let minHeight: CGFloat, button: CGFloat, icon: CGFloat, buttonGap: CGFloat, buttonStart: CGFloat, isTonal: Bool
    let padding: CGFloat, barHeight: CGFloat, barGap: CGFloat, textGap: CGFloat, errorLines: Int
    let nameFont: NSFont, textFont: NSFont
    let nameHeight: CGFloat, textHeight: CGFloat
    /// The longest texts there are. They decide about one or two lines, never the current numbers
    let statusWidth: CGFloat, speedsWidth: CGFloat, stateWidth: CGFloat

    private init(min: CGFloat, button: CGFloat, icon: CGFloat, start: CGFloat, gap: CGFloat, tonal: Bool, padding: CGFloat, bar: CGFloat,
                 barGap: CGFloat, textGap: CGFloat, errorLines: Int, name: CGFloat, text: CGFloat) {
        minHeight = min; self.button = button; self.icon = icon; buttonStart = start; buttonGap = gap; isTonal = tonal
        self.padding = padding; barHeight = bar; self.barGap = barGap; self.textGap = textGap; self.errorLines = errorLines
        nameFont = Theme.font(name); textFont = Theme.font(text)
        func size(_ s: String, _ f: NSFont) -> CGSize { (s as NSString).size(withAttributes: [.font: f]) }
        nameHeight = ceil(size("Ag", nameFont).height)
        textHeight = ceil(size("Ag↓", textFont).height)
        statusWidth = size("Downloading, 88%, 888.88 GB of 888.88 GB, 8h 88m 88s left, 88 peers", textFont).width
        speedsWidth = size("↓ 88.8 MB/s   ↑ 888 kB/s", textFont).width + 6
        stateWidth = size("Downloading, 88%", textFont).width
    }

    static let full = TileMetrics(min: 96, button: 44, icon: 24, start: 0, gap: 12, tonal: true, padding: 10, bar: 8, barGap: 6, textGap: 4,
                                  errorLines: 3, name: 16, text: 14)
    static let half = TileMetrics(min: 48, button: 36, icon: 22, start: 0, gap: 12, tonal: false, padding: 3, bar: 5, barGap: 2, textGap: 2,
                                  errorLines: 1, name: 14, text: 12)
    static let compact = TileMetrics(min: 36, button: 30, icon: 20, start: 3, gap: 15, tonal: false, padding: 2, bar: 4, barGap: 1, textGap: 1,
                                     errorLines: 1, name: 13, text: 11)

    static func of(_ size: Settings.TileSize) -> TileMetrics { size == .full ? full : size == .half ? half : compact }

    /// Left of the texts: margin, checkbox, pause button
    var textStart: CGFloat { 4 + 48 + buttonStart + button + buttonGap }
    func textWidth(_ width: CGFloat) -> CGFloat { max(40, width - textStart - 12) }
    func isOneLine(_ width: CGFloat) -> Bool { statusWidth + speedsWidth + 8 <= textWidth(width) }

    func errorHeight(_ error: String, _ width: CGFloat) -> CGFloat {
        if error.isEmpty { return 0 }
        if errorLines == 1 { return textHeight }
        let needed = (error as NSString).boundingRect(with: CGSize(width: textWidth(width) - 4, height: 1000), options: [.usesLineFragmentOrigin],
                                                      attributes: [.font: textFont]).height
        return min(ceil(needed), textHeight * CGFloat(errorLines))
    }

    func infoHeight(_ error: String, _ width: CGFloat) -> CGFloat {
        nameHeight + barGap + barHeight + textGap + textHeight * (isOneLine(width) ? 1 : 2) + errorHeight(error, width)
    }

    /// With the line below it
    func height(_ error: String, _ width: CGFloat) -> CGFloat { max(minHeight, infoHeight(error, width) + 2 * padding) + 1 }
}

struct TileItem: Equatable {
    var torrent: TorrentInfo
    var isLast: Bool
}

final class TorrentTile: FlippedView {
    private let background = Panel(radius: 12)
    private let select = CheckBox()
    private let pause = IconButton("pause", "Pause")
    private let name = Label("")
    private let bar = SegmentedProgressView()
    /// In one line
    private let status = Label("", Theme.body, Theme.secondaryText)
    /// In two lines
    private let state = Label("", Theme.body, Theme.secondaryText)
    private let numbers = Label("", Theme.body, Theme.secondaryText)
    private let speeds = Label("", Theme.body, Theme.primary)
    private let error = Label("", Theme.body, Theme.error, lines: 3)
    private let line = Panel(Theme.line)
    private var metrics = TileMetrics.full
    private var texts: TileTexts?
    private var torrent: TorrentInfo?
    var onPause: (TorrentInfo) -> Void = { _ in }
    var onSelect: (TorrentInfo, Bool) -> Void = { _, _ in }

    init() {
        super.init(frame: .zero)
        name.lineBreakMode = .byTruncatingMiddle
        speeds.alignment = .right
        for view in [background, select, pause, name, bar, status, state, numbers, speeds, error, line] { addSubview(view) }
        /* The highlight and the checkbox have nothing to do with each other */
        select.color = Theme.secondaryText
        select.onChange = { [unowned self] checked in if let torrent { onSelect(torrent, checked) } }
        pause.action_ = { [unowned self] in if let torrent { onPause(torrent) } }
        setAccessibilityElement(true)
        setAccessibilityRole(.group)
        setMetrics(.full)
    }

    required init?(coder: NSCoder) { fatalError() }

    private func setMetrics(_ new: TileMetrics) {
        metrics = new
        name.font = new.nameFont
        for label in [status, state, numbers, speeds, error] { label.font = new.textFont }
        error.maximumNumberOfLines = new.errorLines
        pause.iconSize = new.icon
        pause.isTonal = new.isTonal
        needsLayout = true
    }

    func show(_ item: TileItem, _ new: TileMetrics, isOpen: Bool, isChecked: Bool) {
        let t = item.torrent
        if new.minHeight != metrics.minHeight { setMetrics(new) }
        torrent = t
        background.fill = isOpen ? Theme.highlight : nil
        select.set(isChecked ? .on : .off)
        select.describe("Select \(t.name)")
        pause.icon = t.isPaused ? "play_arrow" : "pause"
        pause.describe(t.isPaused ? "Resume" : "Pause")
        name.set(t.name)
        if name.toolTip != t.name { name.toolTip = t.name }
        line.isHidden = item.isLast
        bar.set(Self.mode(t), t.totalBytes <= 0 ? 0 : Double(t.receivedBytes) / Double(t.totalBytes))
        let x = TileTexts(t)
        if x != texts {
            func join(_ a: String, _ b: String) -> String { a.isEmpty || b.isEmpty ? a + b : "\(a), \(b)" }
            if x.error != texts?.error { needsLayout = true }
            texts = x
            status.set(join(join(x.state, x.note), x.numbers))
            state.set(x.state)
            let second = join(x.note, x.numbers)
            numbers.set(second.prefix(1).uppercased() + second.dropFirst())
            speeds.set(x.speeds)
            error.set(x.error)
            setAccessibilityLabel("\(t.name), \(status.stringValue), \(x.speeds) \(x.error)")
        }
    }

    private static func mode(_ t: TorrentInfo) -> SegmentedProgressView.Mode {
        if t.isCompleted { return .complete }
        if t.stalled { return .idle }
        switch t.state {
        case .downloadingMetadata: return .searching
        case .checking: return t.waitingForCheck ? .idle : .active
        case .downloading: return t.downloadSpeed > 0 ? .active : .waiting
        default: return .idle
        }
    }

    override func layout() {
        super.layout()
        let m = metrics, w = bounds.width, h = bounds.height - 1
        background.frame = CGRect(x: 4, y: 0, width: max(0, w - 8), height: h)
        line.frame = CGRect(x: 16, y: h, width: max(0, w - 32), height: 1)
        select.frame = CGRect(x: 4, y: 0, width: 48, height: h)
        pause.frame = CGRect(x: 52 + m.buttonStart, y: ((h - m.button) / 2).rounded(), width: m.button, height: m.button)
        let x = m.textStart, tw = m.textWidth(w), errorText = texts?.error ?? ""
        /* The labels have a margin of 2 of their own */
        func place(_ view: NSView, _ x: CGFloat, _ y: CGFloat, _ width: CGFloat, _ height: CGFloat) {
            view.frame = CGRect(x: x - 2, y: y, width: width + 4, height: height)
        }
        var y = ((h - m.infoHeight(errorText, w)) / 2).rounded()
        place(name, x, y, tw, m.nameHeight)
        y += m.nameHeight + m.barGap
        bar.frame = CGRect(x: x, y: y, width: tw, height: m.barHeight)
        y += m.barHeight + m.textGap
        let one = m.isOneLine(w)
        status.isHidden = !one
        state.isHidden = one
        numbers.isHidden = one
        let speedsWidth = min(m.speedsWidth, tw)
        place(speeds, x + tw - speedsWidth, y, speedsWidth, m.textHeight)
        place(one ? status : state, x, y, max(0, tw - speedsWidth - 8), m.textHeight)
        y += m.textHeight
        if !one {
            place(numbers, x, y, tw, m.textHeight)
            y += m.textHeight
        }
        error.isHidden = errorText.isEmpty
        place(error, x, y, tw, m.errorHeight(errorText, w))
    }
}
