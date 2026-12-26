import AppKit

/// The scroll bar is there whenever there is more to see, not only while scrolling. macOS would hide it otherwise
class ScrollView: NSScrollView {
    private final class Bar: NSScroller {
        override class var isCompatibleWithOverlayScrollers: Bool { false }
        override class func scrollerWidth(for controlSize: NSControl.ControlSize, scrollerStyle: NSScroller.Style) -> CGFloat { 14 }
        override func drawKnobSlot(in slotRect: NSRect, highlight flag: Bool) {}
        override func drawKnob() {
            let area = rect(for: .knob).insetBy(dx: 3, dy: 2)
            Theme.outline.setFill()
            NSBezierPath(roundedRect: area, xRadius: area.width / 2, yRadius: area.width / 2).fill()
        }
        override var isOpaque: Bool { false }
    }

    override init(frame: NSRect) {
        super.init(frame: frame)
        verticalScroller = Bar()
        drawsBackground = false
        super.scrollerStyle = .legacy
        hasVerticalScroller = true
        autohidesScrollers = true
        automaticallyAdjustsContentInsets = false
    }

    required init?(coder: NSCoder) { fatalError() }

    /// A text field in which everything fits lets the page around it scroll
    override func scrollWheel(with event: NSEvent) {
        if let outer = superview?.enclosingScrollView, (documentView?.frame.height ?? 0) <= contentSize.height { outer.scrollWheel(with: event) }
        else { super.scrollWheel(with: event) }
    }

    /// macOS sets it to the kind that hides, e.g. when a trackpad is connected
    override var scrollerStyle: NSScroller.Style { get { .legacy } set { super.scrollerStyle = .legacy } }
}

/// A list whose rows are updated in place, so nothing flickers and the position stays
final class ListView<Item: Equatable, Cell: NSView>: ScrollView, NSTableViewDataSource, NSTableViewDelegate {
    private final class Table: NSTableView {
        var menuForRow: (Int) -> NSMenu? = { _ in nil }
        override func menu(for event: NSEvent) -> NSMenu? { menuForRow(row(at: convert(event.locationInWindow, from: nil))) }
        override func validateProposedFirstResponder(_ responder: NSResponder, for event: NSEvent?) -> Bool { true }
        override var acceptsFirstResponder: Bool { false }
    }

    private final class Row: NSTableRowView {
        override func drawBackground(in dirtyRect: NSRect) {}
        override func drawSelection(in dirtyRect: NSRect) {}
    }

    private let table = Table()
    private(set) var items: [Item] = []
    private let id: (Item) -> String
    private let make: () -> Cell
    private let configure: (Cell, Item) -> Void
    private let height: (Item, CGFloat) -> CGFloat
    private var lastWidth: CGFloat = 0
    var onClick: (Item) -> Void = { _ in }
    var onDoubleClick: (Item) -> Void = { _ in }
    var menuFor: (Item) -> NSMenu? = { _ in nil }

    init(id: @escaping (Item) -> String, height: @escaping (Item, CGFloat) -> CGFloat, make: @escaping () -> Cell,
         configure: @escaping (Cell, Item) -> Void) {
        self.id = id
        self.make = make
        self.height = height
        self.configure = configure
        super.init(frame: .zero)
        let column = NSTableColumn(identifier: .init("column"))
        column.resizingMask = .autoresizingMask
        table.addTableColumn(column)
        table.headerView = nil
        table.style = .plain
        table.backgroundColor = .clear
        table.selectionHighlightStyle = .none
        table.intercellSpacing = .zero
        table.columnAutoresizingStyle = .uniformColumnAutoresizingStyle
        table.dataSource = self
        table.delegate = self
        table.target = self
        table.action = #selector(clicked)
        table.doubleAction = #selector(doubleClicked)
        table.menuForRow = { [weak self] row in
            guard let self, self.items.indices.contains(row) else { return nil }
            return self.menuFor(self.items[row])
        }
        documentView = table
    }

    required init?(coder: NSCoder) { fatalError() }

    /// Empty space after the last row
    var bottomSpace: CGFloat = 0

    func update(_ new: [Item]) {
        let old = items
        items = new
        if old.count != new.count || !zip(old, new).allSatisfy({ id($0) == id($1) }) {
            table.reloadData()
            return
        }
        let visible = table.rows(in: table.visibleRect)
        let width = table.bounds.width
        var resized = IndexSet()
        for i in new.indices where old[i] != new[i] {
            if height(old[i], width) != height(new[i], width) { resized.insert(i) }
            if visible.contains(i) || i == visible.upperBound, let cell = table.view(atColumn: 0, row: i, makeIfNecessary: false) as? Cell {
                configure(cell, new[i])
            }
        }
        if !resized.isEmpty { noteHeights(resized) }
    }

    /// When something else than the items changed, e.g. a highlight
    func refresh() {
        table.enumerateAvailableRowViews { row, index in
            if self.items.indices.contains(index), let cell = row.view(atColumn: 0) as? Cell { self.configure(cell, self.items[index]) }
        }
    }

    func rebuild() { table.reloadData() }

    private func noteHeights(_ rows: IndexSet) {
        NSAnimationContext.beginGrouping()
        NSAnimationContext.current.duration = 0
        table.noteHeightOfRows(withIndexesChanged: rows)
        NSAnimationContext.endGrouping()
    }

    override func layout() {
        super.layout()
        let width = table.bounds.width
        if width != lastWidth {
            lastWidth = width
            if !items.isEmpty { noteHeights(IndexSet(items.indices)) }
        }
    }

    @objc private func clicked() { if items.indices.contains(table.clickedRow) { onClick(items[table.clickedRow]) } }
    @objc private func doubleClicked() { if items.indices.contains(table.clickedRow) { onDoubleClick(items[table.clickedRow]) } }

    func numberOfRows(in tableView: NSTableView) -> Int { items.count + (bottomSpace > 0 && !items.isEmpty ? 1 : 0) }
    func tableView(_ tableView: NSTableView, heightOfRow row: Int) -> CGFloat {
        items.indices.contains(row) ? max(1, height(items[row], tableView.bounds.width)) : max(1, bottomSpace)
    }
    func tableView(_ tableView: NSTableView, rowViewForRow row: Int) -> NSTableRowView? { Row() }
    func tableView(_ tableView: NSTableView, shouldSelectRow row: Int) -> Bool { false }
    func tableView(_ tableView: NSTableView, viewFor column: NSTableColumn?, row: Int) -> NSView? {
        guard items.indices.contains(row) else { return nil }
        let name = NSUserInterfaceItemIdentifier("cell")
        let cell: Cell
        if let old = tableView.makeView(withIdentifier: name, owner: nil) as? Cell { cell = old } else {
            cell = make()
            cell.identifier = name
        }
        configure(cell, items[row])
        return cell
    }
}
