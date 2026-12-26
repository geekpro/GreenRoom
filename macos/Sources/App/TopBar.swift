import AppKit
import Engine

/// The bar at the top. It never moves, and everything else opens underneath it
final class TopBar: Panel {
    static let height: CGFloat = 56
    private static let sampleSpeeds = "↓ 88.8 MB/s | ↑ 888 kB/s", sampleSpeed = "↓ 88.8 MB/s"
    private static let speedSize: CGFloat = 16, minScale: CGFloat = 0.8

    struct State: Equatable {
        var total = 0
        var checked = 0
        var isPaneShown = false
        /// The list and not e.g. the settings
        var isListShown = true
        var isNarrow = false
        /// What can't be seen can't be changed by accident either
        var isListVisible: Bool { isListShown && !(isNarrow && isPaneShown) }
    }

    var state = State() { didSet { if state != oldValue { update() } } }
    var showSpeeds = true { didSet { speeds.isHidden = !showSpeeds } }
    private var isStacked = false
    private var total: (Int64, Int64) = (0, 0)

    let selectAll = CheckBox("Select all")
    private let speeds = Label("", Theme.font(16, .medium), Theme.primary, lines: 2)
    let delete = IconButton("delete", "Remove")
    let pane = IconButton("info_pane", "Show details")
    let settings = IconButton("settings", "Settings")
    let menuButton = IconButton("more_vert", "Menu")
    private let line = Panel(Theme.line)

    init() {
        super.init(Theme.bar)
        speeds.alignment = .right
        for view in [selectAll, speeds, delete, pane, settings, menuButton, line] { addSubview(view) }
        setTotals(0, 0)
        update()
    }

    required init?(coder: NSCoder) { fatalError() }

    /// The sum of what the tiles show
    func setTotals(_ download: Int64, _ upload: Int64) {
        total = (download, upload)
        speeds.set(Format.totalSpeeds(download, upload, stacked: isStacked))
    }

    private func update() {
        selectAll.set(state.checked == 0 ? .off : state.checked >= state.total ? .on : .mixed)
        selectAll.isEnabled = state.isListVisible && state.total > 0
        selectAll.isHidden = state.isNarrow && !state.isListVisible
        let text = state.isNarrow ? "" : "Select all"
        if selectAll.text != text { selectAll.text = text }
        selectAll.setAccessibilityLabel("Select all")
        /* Only there when it can do something. It keeps its place, so that no other button moves */
        delete.isHidden = !(state.isListVisible && state.checked > 0)
        pane.isEnabled = state.isListShown
        pane.icon = state.isPaneShown ? "info_pane_on" : "info_pane"
        pane.describe(state.isPaneShown ? "Hide details" : "Show details")
        needsLayout = true
    }

    override func layout() {
        super.layout()
        let h = bounds.height
        line.frame = CGRect(x: 0, y: h - 1, width: bounds.width, height: 1)
        var x = bounds.width - 4
        for button in [menuButton, settings, pane, delete] {
            x -= 48
            button.frame = CGRect(x: x, y: (h - 48) / 2, width: 48, height: 48)
        }
        /* Right above the boxes of the tiles */
        let boxWidth = state.isNarrow ? 48 : selectAll.intrinsicContentSize.width
        selectAll.frame = CGRect(x: 4, y: 0, width: boxWidth, height: h)
        let left = selectAll.isHidden ? 12 : 4 + boxWidth + 8
        fitSpeeds(max(0, x - 2 - left))
        let height = ceil(speeds.fittingSize.height)
        speeds.frame = CGRect(x: left, y: ((h - height) / 2).rounded(), width: max(0, x - 2 - left), height: height)
    }

    /// Smaller text if necessary, and two lines if that isn't enough. It depends only on the space and not on the
    /// current numbers, so nothing changes its size while they count
    private func fitSpeeds(_ width: CGFloat) {
        func measure(_ text: String) -> CGFloat {
            (text as NSString).size(withAttributes: [.font: Theme.font(Self.speedSize, .medium)]).width + 6
        }
        var scale = min(1, width / measure(Self.sampleSpeeds))
        let stacked = scale < Self.minScale
        if stacked { scale = min(Self.minScale, width / measure(Self.sampleSpeed)) }
        let font = Theme.font(max(8, Self.speedSize * scale), .medium)
        if speeds.font != font { speeds.font = font }
        if stacked != isStacked {
            isStacked = stacked
            setTotals(total.0, total.1)
        }
    }
}
