import AppKit
import Engine

/// Copies of everything the details show. Only this class asks the engine for them, on a thread of its own,
/// so the interface never waits
final class DetailsData {
    struct Copy {
        var meta: MetaInfo?
        var advanced: AdvancedTorrentInfo?
        var trackers: [TrackerInfo]?
        var peers: [PeerInfo]?
        var priorities: [FilePriority] = []
        var freeSpace: Int64?
    }

    enum Part { case advanced, trackers, peers, files }

    private let engine: TorrentEngine
    private let queue = DispatchQueue(label: "GreenRoom.details", qos: .userInitiated)
    private(set) var id: String?
    private(set) var copy = Copy()
    private var isBusy = false
    private var waiting: Set<Part> = []
    var onChange: () -> Void = {}

    init(_ engine: TorrentEngine) { self.engine = engine }

    func open(_ id: String?) {
        self.id = id
        copy = Copy()
        waiting = []
        fetch([.advanced, .trackers, .peers, .files])
    }

    /// Requests that come while an answer is still on its way are put together
    func fetch(_ parts: Set<Part>) {
        guard let id else { return }
        if isBusy { waiting.formUnion(parts); return }
        isBusy = true
        let old = copy, folder = engine.torrent(id)?.downloadPath
        queue.async { [engine] in
            var new = old
            if new.meta == nil { new.meta = engine.metaInfo(id) }
            if parts.contains(.advanced) || parts.contains(.files) { new.advanced = engine.advancedInfo(id) ?? new.advanced }
            if parts.contains(.trackers) { new.trackers = engine.trackers(id)?.sorted { $0.url < $1.url } ?? new.trackers }
            if parts.contains(.peers) { new.peers = engine.peers(id)?.sorted { ($0.ip, $0.port) < ($1.ip, $1.port) } ?? new.peers }
            if parts.contains(.files) { new.priorities = engine.filePriorities(id) }
            new.freeSpace = folder.flatMap { TorrentEngine.freeSpace($0) }
            DispatchQueue.main.async {
                self.isBusy = false
                if self.id == id {
                    self.copy = new
                    self.onChange()
                }
                if !self.waiting.isEmpty || self.id != id {
                    let next = self.id == id ? self.waiting : [.advanced, .trackers, .peers, .files]
                    self.waiting = []
                    self.fetch(next)
                }
            }
        }
    }
}

/// The names of the tabs. The selected one is bright and has a line under it
final class TabBar: FlippedView {
    private let buttons: [TabButton]
    private let line = Panel(Theme.line)
    var selected = 0 { didSet { for (i, button) in buttons.enumerated() { button.isSelected_ = i == selected } } }

    private final class TabButton: BaseButton {
        let text: String
        var isSelected_ = false { didSet { needsDisplay = true; setAccessibilityValue(isSelected_ ? 1 : 0) } }

        init(_ text: String) {
            self.text = text
            super.init()
            setAccessibilityLabel(text)
            setAccessibilityRole(.radioButton)
            setAccessibilitySubrole(.tabButtonSubrole)
        }

        required init?(coder: NSCoder) { fatalError() }

        var attributes: [NSAttributedString.Key: Any] {
            [.font: Theme.font(14, .medium), .foregroundColor: isSelected_ ? Theme.primary : Theme.tabNotSelected]
        }
        var textWidth: CGFloat { ceil((text as NSString).size(withAttributes: attributes).width) }

        override func draw(_ dirtyRect: NSRect) {
            if isHovering || isHighlighted { fill(bounds, radius: 0, Theme.primary.withAlphaComponent(isHighlighted ? 0.2 : 0.08)) }
            let size = (text as NSString).size(withAttributes: attributes)
            (text as NSString).draw(at: CGPoint(x: bounds.midX - size.width / 2, y: bounds.midY - size.height / 2), withAttributes: attributes)
            if isSelected_ { fill(CGRect(x: bounds.midX - size.width / 2, y: bounds.maxY - 3, width: size.width, height: 3), radius: 1.5, Theme.primary) }
        }

        override func drawFocusRingMask() { bounds.insetBy(dx: 2, dy: 2).fill() }
        override var focusRingMaskBounds: NSRect { bounds }
    }

    init(_ names: [String], onSelect: @escaping (Int) -> Void) {
        buttons = names.map(TabButton.init)
        super.init(frame: .zero)
        addSubview(line)
        for (i, button) in buttons.enumerated() {
            button.action_ = { onSelect(i) }
            addSubview(button)
        }
        selected = 0
        setAccessibilityRole(.tabGroup)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layout() {
        super.layout()
        line.frame = CGRect(x: 0, y: bounds.height - 1, width: bounds.width, height: 1)
        let widths = buttons.map { $0.textWidth }
        /* The rest of the width is shared, as far as the names leave any */
        let extra = max(0, min(48, (bounds.width - widths.reduce(0, +)) / CGFloat(buttons.count)))
        var x: CGFloat = 0
        for (button, width) in zip(buttons, widths) {
            button.frame = CGRect(x: x, y: 0, width: width + extra, height: bounds.height)
            x += width + extra
        }
    }
}

final class DetailsPane: Panel {
    enum Tab: Int, CaseIterable {
        case state, info, files, trackers, peers, about
        var title: String { ["State", "Info", "Files", "Trackers", "Peers", "About"][rawValue] }
    }

    private let engine: TorrentEngine
    private let data: DetailsData
    private var tabs: TabBar!
    private let state = StatePage()
    private let info: InfoPage
    private let files: FilesPage
    private let trackers = TrackersPage()
    private let peers = PeersPage()
    private let about: AboutPage
    private let blank = FlippedView()
    private let edge = Panel(Theme.line)
    private(set) var tab = Tab.state
    private var torrent: TorrentInfo?
    var id: String? { data.id }
    /// While it's hidden nothing is asked or drawn
    var isShown = false { didSet { if isShown && !oldValue { refresh() } } }

    init(_ engine: TorrentEngine, window: @escaping () -> MainView?) {
        self.engine = engine
        data = DetailsData(engine)
        info = InfoPage(engine, window)
        files = FilesPage(engine, window)
        about = AboutPage { window()?.showMessage($0) }
        super.init(Theme.background)
        blocksClicks = true
        tabs = TabBar(Tab.allCases.map(\.title)) { [unowned self] in select(Tab(rawValue: $0)!) }
        addSubview(tabs)
        for page in [state, info, files, trackers, peers, about, blank, edge] { addSubview(page) }
        trackers.onDelete = { [unowned self] url in
            guard let id else { return }
            window()?.ask("Delete selected tracker?", text: url, confirm: "Delete") {
                engine.deleteTrackers(id, [url])
                self.data.fetch([.trackers])
            }
        }
        files.onChange = { [unowned self] in data.fetch([.files]) }
        data.onChange = { [unowned self] in show() }
        select(.about)
    }

    required init?(coder: NSCoder) { fatalError() }

    /// Nil: no torrent. Then only the tab About has something to show
    func open(_ id: String?) {
        if id != nil && id == self.id { return }
        if id == nil { select(.about) } else if tab == .about || self.id == nil { select(.state) }
        torrent = nil
        files.reset()
        info.reset()
        data.open(id)
        show()
    }

    func select(_ tab: Tab) {
        self.tab = tab
        tabs.selected = tab.rawValue
        refresh()
    }

    /// With every update of the list
    func update(_ torrent: TorrentInfo?) {
        self.torrent = torrent
        if isShown { refresh() }
    }

    private func refresh() {
        show()
        switch tab {
        case .state: data.fetch([.advanced])
        case .info: data.fetch([])
        case .files: data.fetch([.files])
        case .trackers: data.fetch([.trackers])
        case .peers: data.fetch([.peers])
        case .about: break
        }
    }

    private func show() {
        let pages: [NSView] = [state, info, files, trackers, peers, about]
        let current = tab == .about ? about : id == nil ? blank : pages[tab.rawValue]
        for page in pages + [blank] { page.isHidden = page !== current }
        guard id != nil else { return }
        let copy = data.copy
        switch tab {
        case .state: state.show(torrent, copy)
        case .info: info.show(id!, torrent, copy)
        case .files: files.show(id!, torrent, copy)
        case .trackers: trackers.show(copy.trackers)
        case .peers: peers.show(copy.peers, torrent?.state)
        case .about: break
        }
    }

    /// The files that the menu of the bar acts on, nil if there are none
    var highlightedFiles: FilesPage? { isShown && tab == .files && id != nil && files.hasHighlight ? files : nil }

    override func layout() {
        super.layout()
        edge.frame = CGRect(x: 0, y: 0, width: 1, height: bounds.height)
        tabs.frame = CGRect(x: 1, y: 0, width: bounds.width - 1, height: 48)
        for page in [state, info, files, trackers, peers, about, blank] {
            page.frame = CGRect(x: 1, y: 48, width: max(0, bounds.width - 1), height: max(0, bounds.height - 48))
        }
    }
}

// MARK: State

/// Tiles that only show something and never react
private final class StatePage: ScrollingPage {
    private var values: [String: Label] = [:]

    init() {
        super.init(padding: 16, spacing: 8)
        func card(_ title: String, _ icon: String?) -> NSView {
            let value = Label("", Theme.body, Theme.text, lines: 2)
            values[title] = value
            return Card(title, icon: icon, [value])
        }
        func row(_ a: NSView, _ b: NSView) {
            let row = NSStackView(views: [a, b])
            row.distribution = .fillEqually
            row.alignment = .top
            row.spacing = 8
            a.heightAnchor.constraint(equalTo: b.heightAnchor).isActive = true
            add(row)
        }
        add(card("Speed", "speed"))
        row(card("Seeds", "hub"), card("Leechers", "hub"))
        row(card("Share ratio", nil), card("Availability", nil))
        row(card("Downloaded", "download"), card("ETA", "schedule"))
        row(card("Uploaded", "upload"), card("Pieces", "grid_view"))
        row(card("Active time", "schedule"), card("Seeding time", "schedule"))
    }

    required init?(coder: NSCoder) { fatalError() }

    func show(_ t: TorrentInfo?, _ copy: DetailsData.Copy) {
        let a = copy.advanced ?? AdvancedTorrentInfo()
        func set(_ title: String, _ text: String) { values[title]!.set(text) }
        set("Speed", "↓ \(Format.size(t?.downloadSpeed ?? 0))/s | ↑ \(Format.size(t?.uploadSpeed ?? 0))/s")
        set("Seeds", "\(a.seeds) (\(a.totalSeeds))")
        set("Leechers", "\(a.leechers) (\(a.totalLeechers))")
        set("Share ratio", String(format: "%.3f", a.shareRatio))
        set("Availability", String(format: "%.3f", a.availability))
        set("Downloaded", "\(Format.size(t?.receivedBytes ?? 0))/\(Format.size(t?.totalBytes ?? 0)) (\(t?.progress ?? 0)%)")
        set("ETA", Format.eta(t?.eta ?? 0))
        set("Uploaded", Format.size(t?.uploadedBytes ?? 0))
        set("Pieces", "\(a.downloadedPieces)/\(copy.meta?.pieces ?? 0) (\(Format.size(Int64(copy.meta?.pieceLength ?? 0))))")
        set("Active time", Format.duration(a.activeTime))
        set("Seeding time", Format.duration(a.seedingTime))
    }
}

// MARK: Info

private final class InfoPage: ScrollingPage {
    private let engine: TorrentEngine
    private let mainView: () -> MainView?
    private var id = ""
    private let size = Label(""), free = Label("", Theme.font(14), Theme.secondaryText)
    private let name = Label("", Theme.body, Theme.text, lines: 0)
    private let folder = Label("", Theme.body, Theme.text, lines: 0)
    private let sequential = Switch("Sequential download"), edges = Switch("Download first and last pieces first")
    private let session = (0..<4).map { _ in Label("") }
    private let checksum = Label("", Theme.body, Theme.text, lines: 0), added = Label("")
    private let created = Label(""), comment = Label("", Theme.body, Theme.text, lines: 0), program = Label("", Theme.body, Theme.text, lines: 0)
    private var createdCard: Card!, commentCard: Card!, programCard: Card!

    init(_ engine: TorrentEngine, _ window: @escaping () -> MainView?) {
        self.engine = engine
        mainView = window
        super.init(padding: 16, spacing: 8)
        for label in [name, folder, checksum, comment, program] {
            label.isSelectable = true
            label.lineBreakMode = .byCharWrapping
        }
        for label in [name, comment, program] { label.lineBreakMode = .byWordWrapping }
        func option(_ text: String, _ control: Switch, _ change: @escaping (Bool) -> Void) -> NSView {
            control.onChange = change
            let row = NSStackView(views: [Label(text, Theme.body, Theme.text, lines: 3), NSView(), control])
            row.spacing = 8
            return row
        }
        let editName = IconButton("edit", "Edit torrent name") { [unowned self] in changeName() }
        let choose = IconButton("folder", "Choose folder") { [unowned self] in changeFolder() }
        for button in [editName, choose] {
            button.isTonal = true
            button.color = Theme.onSecondaryContainer
        }
        add(Card("Size and files", icon: "storage", [size, free]))
        add(Card("Name", icon: nil, [name], button: editName))
        add(Card("Download folder", icon: "folder", [folder], button: choose))
        add(Card("Options", icon: "tune", [
            option("Sequential download", sequential) { [unowned self] in engine.setSequentialDownload(id, $0) },
            option("Download first and last pieces first", edges) { [unowned self] in engine.setFirstLastPiecePriority(id, $0) },
        ]))
        add(Card("Since the app was started", icon: "speed", session))
        add(Card("Checksum", icon: "lock", [checksum]))
        add(Card("Added", icon: "calendar_month", [added]))
        createdCard = Card("Created", icon: "calendar_month", [created])
        commentCard = Card("Comment", icon: "comment", [comment])
        programCard = Card("Created in program", icon: "edit", [program])
        for card in [createdCard!, commentCard!, programCard!] { add(card) }
    }

    required init?(coder: NSCoder) { fatalError() }

    func reset() { scrollToTop() }

    func show(_ id: String, _ t: TorrentInfo?, _ copy: DetailsData.Copy) {
        self.id = id
        guard let torrent = engine.torrent(id) else { return }
        let meta = copy.meta ?? MetaInfo()
        size.set("\(Format.size(meta.size)) • \(Format.count(meta.fileCount, "file", "files"))")
        free.set(copy.freeSpace.map { "\(Format.size($0)) free" } ?? "")
        name.set(torrent.name)
        folder.set(torrent.downloadPath)
        sequential.isOn = torrent.sequentialDownload
        edges.isOn = torrent.firstLastPiecePriority
        let stats = engine.sessionStats
        session[0].set("Downloaded: \(Format.size(stats.downloaded))")
        session[1].set("Uploaded: \(Format.size(stats.uploaded))")
        session[2].set("Computers in the DHT network: \(stats.dhtNodes)")
        session[3].set("Listening port: \(stats.port <= 0 ? "N/A" : String(stats.port))")
        checksum.set(id)
        added.set(Format.date(Double(torrent.dateAdded) / 1000))
        created.set(Format.date(Double(meta.creationDate)))
        createdCard.isHidden = meta.creationDate == 0
        comment.set(meta.comment)
        commentCard.isHidden = meta.comment.isEmpty
        program.set(meta.createdBy)
        programCard.isHidden = meta.createdBy.isEmpty
    }

    private func changeName() {
        guard let old = engine.torrent(id)?.name else { return }
        let id = id, field = Field(nil)
        field.text = old
        mainView()?.show(Dialog(title: "Edit torrent name", content: [field], confirm: "OK", first: field.input) { [engine] in
            let name = field.text.trimmingCharacters(in: .whitespacesAndNewlines)
            if name.isEmpty { field.setError("Enter a name"); return false }
            engine.setName(id, name)
            return true
        })
    }

    private func changeFolder() {
        guard let old = engine.torrent(id)?.downloadPath else { return }
        let id = id
        mainView()?.chooseFolder("Select a folder to save", old) { [engine] in engine.setDownloadFolder(id, $0) }
    }
}

// MARK: Files

private struct FileRow: Equatable {
    var item: FileTree.Item?
    var isHighlighted = false
}

private final class FileCell: FlippedView {
    static let height: CGFloat = 90
    private let background = Panel(radius: 12)
    private let check = CheckBox()
    private let name = Label(""), details = Label("", Theme.font(14), Theme.secondaryText, lines: 2)
    private let bar = Panel(Theme.segmentOff, radius: 2), filled = Panel(Theme.primary, radius: 2)
    private let icon = IconView()
    private var row = FileRow()
    var onCheck: (String, Bool) -> Void = { _, _ in }

    init() {
        super.init(frame: .zero)
        name.lineBreakMode = .byTruncatingMiddle
        for view in [background, icon, check, name, details, bar, filled] { addSubview(view) }
        check.color = Theme.secondaryText
        check.onChange = { [unowned self] checked in if let item = row.item { onCheck(item.name, checked) } }
    }

    required init?(coder: NSCoder) { fatalError() }

    private static func priorityName(_ priority: FilePriority?) -> String {
        switch priority {
        case .normal: return "Normal"
        case .low: return "Low"
        case .high: return "High"
        case .ignore: return "Ignore"
        case nil: return "Mixed"
        }
    }

    func show(_ row: FileRow) {
        self.row = row
        background.fill = row.isHighlighted ? Theme.highlight : nil
        let isUp = row.item == nil
        icon.icon = isUp ? "arrow_upward_alt" : row.item!.isFile ? "file" : "folder"
        for view in [check, details, bar, filled] { view.isHidden = isUp }
        name.set(row.item?.name ?? "..")
        if let item = row.item {
            let percent = item.size == 0 ? 100 : Int(item.receivedBytes * 100 / item.size)
            check.set(item.priority == .ignore ? .off : .on)
            check.describe("Download \(item.name)")
            if name.toolTip != item.name { name.toolTip = item.name }
            details.set("\(Self.priorityName(item.priority)) • \(Format.size(item.receivedBytes))/\(Format.size(item.size)) • \(percent)%\n"
                + "Availability: " + (item.availability < 0 ? "N/A" : String(format: "%.1f%%", min(1, item.availability) * 100)))
            bar.isHidden = percent == 100
            filled.isHidden = percent == 100
        }
        needsLayout = true
    }

    override func layout() {
        super.layout()
        let w = bounds.width
        icon.frame = CGRect(x: 16, y: (bounds.height - 24) / 2, width: 24, height: 24)
        background.frame = CGRect(x: 4, y: 1, width: max(0, w - 8), height: bounds.height - 2)
        guard let item = row.item else {
            name.frame = CGRect(x: 52, y: (bounds.height - 20) / 2, width: max(0, w - 68), height: 20)
            return
        }
        name.frame = CGRect(x: 50, y: 11, width: max(0, w - 50 - 56), height: 20)
        check.frame = CGRect(x: w - 56, y: 0, width: 48, height: bounds.height)
        let width = max(0, w - 52 - 60)
        bar.frame = CGRect(x: 52, y: 36, width: width, height: 4)
        filled.frame = CGRect(x: 52, y: 36, width: item.size == 0 ? width : width * CGFloat(item.receivedBytes) / CGFloat(item.size), height: 4)
        details.frame = CGRect(x: 50, y: 44, width: width + 4, height: 36)
    }
}

final class FilesPage: FlippedView {
    private let engine: TorrentEngine
    private let mainView: () -> MainView?
    private let sizes = Label("", Theme.font(14, .medium)), free = Label("", Theme.font(14), Theme.secondaryText)
    private let line = Panel(Theme.line)
    private var list: ListView<FileRow, FileCell>!
    private let empty = Label("", Theme.body, Theme.secondaryText)
    private var tree: FileTree?
    private var id = ""
    private var highlighted: Set<String> = []
    private var freeSpace: Int64?
    var onChange: () -> Void = {}

    init(_ engine: TorrentEngine, _ window: @escaping () -> MainView?) {
        self.engine = engine
        mainView = window
        super.init(frame: .zero)
        list = ListView(id: { $0.item?.name ?? ".." }, height: { row, _ in row.item == nil ? 48 : FileCell.height },
                        make: { [unowned self] in
                            let cell = FileCell()
                            cell.onCheck = { [unowned self] in setPriority([$0], $1 ? .normal : .ignore) }
                            return cell
                        }, configure: { $0.show($1) })
        list.onClick = { [unowned self] row in clicked(row) }
        list.onDoubleClick = { [unowned self] row in doubleClicked(row) }
        empty.alignment = .center
        for view in [sizes, free, line, list!, empty] { addSubview(view) }
    }

    required init?(coder: NSCoder) { fatalError() }

    func reset() {
        tree = nil
        highlighted = []
        list.update([])
    }

    func show(_ id: String, _ t: TorrentInfo?, _ copy: DetailsData.Copy) {
        self.id = id
        freeSpace = copy.freeSpace
        if tree == nil, let meta = copy.meta, !meta.files.isEmpty { tree = FileTree(meta.files) }
        for view in [sizes, free, line, list!] { view.isHidden = tree == nil }
        empty.isHidden = tree != nil
        empty.set(t?.state == .downloadingMetadata || (t != nil && t!.totalBytes == 0) ? "Waiting for metadata" : "Loading")
        guard let tree else { return }
        tree.update(priorities: copy.priorities)
        tree.update(received: copy.advanced?.filesReceivedBytes ?? [], availability: copy.advanced?.filesAvailability ?? [])
        free.set(copy.freeSpace.map { "\(Format.size($0)) free" } ?? "")
        showRows()
    }

    private func showRows() {
        guard let tree else { return }
        sizes.set("\(Format.size(tree.selectedSize)) of \(Format.size(tree.totalSize)) selected")
        list.update((tree.hasParent ? [FileRow()] : []) + tree.items.map { FileRow(item: $0, isHighlighted: highlighted.contains($0.name)) })
    }

    // MARK: Highlight and priority

    var hasHighlight: Bool { !highlighted.isEmpty }

    /// Nil if they have different ones
    var highlightedPriority: FilePriority? {
        let priorities = Set(tree?.items.filter { highlighted.contains($0.name) }.map(\.priority) ?? [])
        return priorities.count == 1 ? priorities.first! : nil
    }

    func setHighlightedPriority(_ priority: FilePriority) {
        let names = Array(highlighted)
        highlighted = []
        setPriority(names, priority)
    }

    private func setPriority(_ names: [String], _ priority: FilePriority) {
        guard let tree else { return }
        let indexes = tree.indexes(names)
        engine.setFilePriorities(id, Dictionary(uniqueKeysWithValues: indexes.map { ($0, priority) }))
        tree.set(indexes, priority)
        showRows()
        if let freeSpace, freeSpace < tree.selectedSize {
            mainView()?.showMessage("Not enough free space there to download the selected files.")
        }
        onChange()
    }

    private func clicked(_ row: FileRow) {
        guard let item = row.item else { return }
        if highlighted.remove(item.name) == nil { highlighted.insert(item.name) }
        showRows()
    }

    private func doubleClicked(_ row: FileRow) {
        guard let tree else { return }
        guard let item = row.item else {
            /* What can't be seen can't be changed */
            highlighted = []
            tree.up()
            return showRows()
        }
        /* The first of the two clicks has changed the highlight */
        if highlighted.remove(item.name) == nil { highlighted.insert(item.name) }
        if item.isFile {
            showRows()
            open(item)
        } else {
            highlighted = []
            tree.enter(item.name)
            showRows()
        }
    }

    // MARK: Opening

    private func open(_ item: FileTree.Item) {
        guard let index = item.index, let path = tree?.path(index), let torrent = engine.torrent(id) else { return }
        let notDownloaded = "Can't open file. Insufficient data downloaded."
        let isUnfinished = item.receivedBytes < item.size && FileKind.isMedia(item.name)
        if isUnfinished && item.receivedBytes == 0 { mainView()?.showMessage(notDownloaded); return }
        if isUnfinished && !(torrent.sequentialDownload && torrent.firstLastPiecePriority) {
            /* A player needs the start of the file, often its end too, and then one piece after the other */
            mainView()?.showMessage("To play while downloading, enable both switches under Options in the Info tab.", seconds: MessageBar.time + 2)
            return
        }
        let file = URL(fileURLWithPath: torrent.downloadPath).appendingPathComponent(path)
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let exists = FileManager.default.fileExists(atPath: file.path)
            let canOpen = exists && (!isUnfinished || FileKind.hasStart(file))
            DispatchQueue.main.async {
                guard let window = self?.mainView() else { return }
                if !canOpen {
                    window.showMessage(item.receivedBytes < item.size ? notDownloaded : "Can't open file. It may have been moved or deleted.")
                } else if !NSWorkspace.shared.open(file) {
                    window.showMessage("Can't open file. No app on this Mac can open it.")
                }
            }
        }
    }

    override func layout() {
        super.layout()
        let w = bounds.width
        sizes.frame = CGRect(x: 48, y: 8, width: max(0, w - 64), height: 18)
        free.frame = CGRect(x: 48, y: 28, width: max(0, w - 64), height: 18)
        line.frame = CGRect(x: 0, y: 55, width: w, height: 1)
        list.frame = CGRect(x: 0, y: 56, width: w, height: max(0, bounds.height - 56))
        empty.frame = CGRect(x: 16, y: bounds.midY - 10, width: max(0, w - 32), height: 20)
    }

    override func draw(_ dirtyRect: NSRect) {
        if tree != nil { Icon.named("checklist").draw(in: CGRect(x: 16, y: 16, width: 24, height: 24), color: Theme.primary) }
    }
}

// MARK: Trackers

private final class TrackerCell: FlippedView {
    private let url = Label(""), status = Label("", Theme.font(14), Theme.secondaryText), message = Label("", Theme.font(14), Theme.secondaryText, lines: 3)
    private let line = Panel(Theme.line)

    init() {
        super.init(frame: .zero)
        url.lineBreakMode = .byTruncatingMiddle
        for view in [url, status, message, line] { addSubview(view) }
    }

    required init?(coder: NSCoder) { fatalError() }

    static func height(_ t: TrackerInfo, _ width: CGFloat) -> CGFloat {
        if t.message.isEmpty { return 60 }
        let text = (t.message as NSString).boundingRect(with: CGSize(width: max(50, width - 36), height: 1000), options: [.usesLineFragmentOrigin],
                                                        attributes: [.font: Theme.font(14)]).height
        return 62 + min(ceil(text), 54)
    }

    func show(_ t: TrackerInfo) {
        url.set(t.url)
        url.toolTip = t.url
        switch t.status {
        case .working: status.set("Working")
        case .updating: status.set("Updating…")
        case .notContacted: status.set("Not contacted yet")
        case .notWorking: status.set("Not working")
        case .unknown: status.set("")
        }
        status.set(t.status == .notWorking ? Theme.error : t.status == .working ? Theme.primary : Theme.secondaryText)
        message.set(t.message)
    }

    override func layout() {
        super.layout()
        let w = max(0, bounds.width - 28)
        url.frame = CGRect(x: 14, y: 10, width: w, height: 20)
        status.frame = CGRect(x: 14, y: 32, width: w, height: 18)
        message.frame = CGRect(x: 14, y: 50, width: w, height: max(0, bounds.height - 60))
        line.frame = CGRect(x: 16, y: bounds.height - 1, width: max(0, bounds.width - 32), height: 1)
    }
}

private final class TrackersPage: FlippedView {
    private let list = ListView<TrackerInfo, TrackerCell>(id: { $0.url }, height: TrackerCell.height, make: { TrackerCell() }, configure: { $0.show($1) })
    private let empty = Placeholder()
    var onDelete: (String) -> Void = { _ in }

    init() {
        super.init(frame: .zero)
        list.menuFor = { [unowned self] tracker in
            NSMenu([MenuItem("Copy address") { copyText(tracker.url) }, MenuItem("Delete tracker") { self.onDelete(tracker.url) }])
        }
        for view in [list, empty] {
            view.autoresizingMask = [.width, .height]
            addSubview(view)
        }
    }

    required init?(coder: NSCoder) { fatalError() }

    func show(_ trackers: [TrackerInfo]?) {
        empty.set(trackers == nil ? "Loading" : "No trackers")
        empty.isHidden = trackers?.isEmpty == false
        list.update(trackers ?? [])
    }
}

func copyText(_ text: String) {
    NSPasteboard.general.clearContents()
    NSPasteboard.general.setString(text, forType: .string)
}

// MARK: Peers

private final class PeerCell: FlippedView {
    static let height: CGFloat = 53
    private let address = Label("", Theme.font(14)), security = Label("", Theme.font(14)), speeds = Label("", Theme.font(14), Theme.primary)
    private let details = Label("", Theme.font(12), Theme.secondaryText)
    private let line = Panel(Theme.line)

    init() {
        super.init(frame: .zero)
        speeds.alignment = .right
        for view in [address, security, speeds, details, line] { addSubview(view) }
    }

    required init?(coder: NSCoder) { fatalError() }

    func show(_ p: PeerInfo) {
        address.set(p.ip)
        address.toolTip = p.ip
        switch p.security {
        case .encrypted: security.set("Encrypted")
        case .notEncrypted: security.set("Not encrypted")
        case .unknown: security.set("Connecting")
        }
        security.set(p.security == .notEncrypted ? Theme.notEncrypted : Theme.secondaryText)
        speeds.set(Format.tileSpeeds(Int64(p.downSpeed), Int64(p.upSpeed)))
        let kind = p.connection == .web ? "Web" : p.connection == .utp ? "µTP" : "BitTorrent"
        details.set("Has \(p.progress)%, \(kind)\(p.client.isEmpty ? "" : ", \(p.client)"), ↓ \(Format.size(p.totalDownload)) ↑ \(Format.size(p.totalUpload)) in total")
        details.toolTip = details.stringValue
    }

    override func layout() {
        super.layout()
        let w = bounds.width
        let isNarrow = w < 400
        let speedsWidth: CGFloat = min(170, w * 0.45)
        let rest = max(0, w - 28 - speedsWidth)
        let addressWidth = isNarrow ? rest * 0.55 : min(rest * 0.6, 260)
        address.frame = CGRect(x: 14, y: 8, width: addressWidth, height: 18)
        security.frame = CGRect(x: 14 + addressWidth + 4, y: 8, width: max(0, rest - addressWidth - 8), height: 18)
        speeds.frame = CGRect(x: w - 14 - speedsWidth, y: 8, width: speedsWidth, height: 18)
        details.frame = CGRect(x: 14, y: 28, width: max(0, w - 28), height: 16)
        line.frame = CGRect(x: 16, y: bounds.height - 1, width: max(0, w - 32), height: 1)
    }
}

private final class PeersPage: FlippedView {
    private let summary = Label("", Theme.sectionTitle)
    private let list = ListView<PeerInfo, PeerCell>(id: { "\($0.ip) \($0.port)" }, height: { _, _ in PeerCell.height },
                                                    make: { PeerCell() }, configure: { $0.show($1) })
    private let empty = Placeholder()

    init() {
        super.init(frame: .zero)
        list.menuFor = { peer in NSMenu([MenuItem("Copy address") { copyText(peer.ip) }]) }
        for view in [summary, list, empty] { addSubview(view) }
    }

    required init?(coder: NSCoder) { fatalError() }

    func show(_ peers: [PeerInfo]?, _ state: StateCode?) {
        if peers == nil { empty.set("Loading") } else {
            switch state {
            case .paused: empty.set("Paused. No peers connected")
            case .downloading, .downloadingMetadata, .seeding: empty.set("No peers connected. Attempting to reconnect…")
            default: empty.set("No peers connected")
            }
        }
        let all = peers ?? []
        empty.isHidden = !all.isEmpty
        summary.isHidden = all.isEmpty
        /* Peers that are still being called aren't counted */
        let connected = all.filter { $0.security != .unknown }.count, encrypted = all.filter { $0.security == .encrypted }.count
        summary.set("\(Format.count(connected, "peer", "peers")), \(encrypted) encrypted")
        list.update(all)
    }

    override func layout() {
        super.layout()
        summary.frame = CGRect(x: 14, y: 12, width: max(0, bounds.width - 28), height: 18)
        list.frame = CGRect(x: 0, y: 40, width: bounds.width, height: max(0, bounds.height - 40))
        empty.frame = bounds
    }
}
