import AppKit
import Engine
import UniformTypeIdentifiers

/// Everything in the window: the bar, the list, the details beside or above it, and pages and questions in front of them
final class MainView: Panel {
    private static let narrow: CGFloat = 680, minListWidth: CGFloat = 380, slideTime = 0.2

    private let engine: TorrentEngine
    private var settings: Settings { engine.settings }
    let bar = TopBar()
    private let body_ = FlippedView()
    private var list: ListView<TileItem, TorrentTile>!
    private let empty = Placeholder()
    private let wheel = DaisyWheelView()
    private let addButton = IconButton("add", "Add a torrent")
    private var details: DetailsPane!
    private let messages = MessageBar()
    private var overlay: OverlayPage?
    private var settingsPage: SettingsPage?

    private var torrents: [TorrentInfo] = []
    private var isLoaded = false
    private var checked: Set<String> = []
    private var isPaneShown = false
    private var isSliding = false
    private var metrics = TileMetrics.full
    /// A click on a notification that came before the list
    private var openLater: String?
    var onQuit: () -> Void = {}

    init(_ engine: TorrentEngine) {
        self.engine = engine
        super.init(Theme.background)
        metrics = .of(settings.tileSize)
        list = ListView(id: { $0.torrent.id }, height: { [unowned self] in metrics.height(TileTexts($0.torrent).error, $1) },
                        make: { [unowned self] in makeTile() },
                        configure: { [unowned self] tile, item in
                            tile.show(item, metrics, isOpen: item.torrent.id == highlightedId, isChecked: checked.contains(item.torrent.id))
                        })
        list.onClick = { [unowned self] in clicked($0.torrent.id) }
        /* So that the button never covers the last tile */
        list.bottomSpace = 88
        details = DetailsPane(engine) { [weak self] in self }
        empty.set("No torrents")
        empty.isHidden = true
        details.isHidden = true
        addButton.isTonal = true
        addButton.corner = 16
        addButton.tone = Theme.primaryContainer
        addButton.color = Theme.onPrimaryContainer
        addButton.action_ = { [unowned self] in showAddMenu() }
        for view in [list!, empty, wheel, addButton, details!] { body_.addSubview(view) }
        body_.wantsLayer = true
        body_.layer?.masksToBounds = true
        for view in [body_, bar, messages] { addSubview(view) }
        bar.selectAll.onChange = { [unowned self] _ in selectAll() }
        bar.delete.action_ = { [unowned self] in removeChecked() }
        bar.pane.action_ = { [unowned self] in setPane(!isPaneShown, byHand: true) }
        bar.settings.action_ = { [unowned self] in toggleSettings() }
        bar.menuButton.action_ = { [unowned self] in showMenu() }
        bar.showSpeeds = settings.showTotalSpeeds
        NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard event.keyCode == 53, let self, let window, event.window === window, window.attachedSheet == nil else { return event }
            return goBack() ? nil : event
        }
        settings.observe { [weak self] key in DispatchQueue.main.async { self?.settingChanged(key) } }
    }

    required init?(coder: NSCoder) { fatalError() }

    /// Before the window appears for the first time
    func restorePane() { if settings.detailsShown && !isNarrow { setPane(true, byHand: false, animate: false) } }

    private func settingChanged(_ key: Settings.Key) {
        switch key {
        case .tileSize:
            metrics = .of(settings.tileSize)
            list.rebuild()
        case .showTotalSpeeds: bar.showSpeeds = settings.showTotalSpeeds
        default: break
        }
    }

    // MARK: Layout

    private var isNarrow: Bool { bounds.width < Self.narrow }
    private var listWidth: CGFloat { isNarrow ? bounds.width : max(Self.minListWidth, (bounds.width / 2).rounded()) }

    override func layout() {
        super.layout()
        let w = bounds.width, top = TopBar.height
        bar.frame = CGRect(x: 0, y: 0, width: w, height: top)
        body_.frame = CGRect(x: 0, y: top, width: w, height: max(0, bounds.height - top))
        overlay?.frame = body_.frame
        if !isSliding { layoutPane(shown: isPaneShown) }
        layoutList(isPaneShown && !isNarrow ? listWidth : w)
        messages.place(in: body_.frame)
        updateBar()
    }

    private func layoutPane(shown: Bool) {
        let h = body_.bounds.height, x = isNarrow ? 0 : listWidth
        details.frame = CGRect(x: shown ? x : bounds.width, y: 0, width: bounds.width - x, height: h)
        details.isHidden = !shown
    }

    private func layoutList(_ width: CGFloat) {
        let area = CGRect(x: 0, y: 0, width: width, height: body_.bounds.height)
        list.frame = area
        empty.frame = area
        wheel.frame = CGRect(x: area.midX - 24, y: area.midY - 24, width: 48, height: 48)
        addButton.frame = CGRect(x: area.maxX - 72, y: area.maxY - 72, width: 56, height: 56)
    }

    /// By hand: remembered for the next start
    private func setPane(_ shown: Bool, byHand: Bool, animate: Bool = true) {
        if byHand && !isNarrow { settings.detailsShown = shown }
        if shown && details.id == nil, let first = torrents.first { details.open(first.id) }
        if shown != isPaneShown {
            isPaneShown = shown
            details.isShown = shown
            if shown { showDetails() }
            if animate && Ticker.isAnimationAllowed && window != nil { slide(shown) } else { needsLayout = true }
        }
        list.refresh()
        updateBar()
    }

    private func slide(_ shown: Bool) {
        let x = isNarrow ? 0 : listWidth, wasHidden = details.isHidden
        isSliding = true
        details.isHidden = false
        if wasHidden { details.frame = CGRect(x: bounds.width, y: 0, width: bounds.width - x, height: body_.bounds.height) }
        details.layoutSubtreeIfNeeded()
        needsLayout = true
        /* The list already has its new width underneath */
        if !shown { layoutList(bounds.width) }
        NSAnimationContext.runAnimationGroup { context in
            context.duration = Self.slideTime
            context.timingFunction = CAMediaTimingFunction(controlPoints: 0.4, 0, 0.2, 1)
            details.animator().setFrameOrigin(NSPoint(x: shown ? x : bounds.width, y: 0))
        } completionHandler: { [weak self] in
            guard let self, isPaneShown == shown else { return }
            isSliding = false
            needsLayout = true
        }
    }

    private func updateBar() {
        bar.state = TopBar.State(total: torrents.count, checked: checked.count, isPaneShown: isPaneShown, isListShown: overlay == nil, isNarrow: isNarrow)
    }

    // MARK: The list

    private func makeTile() -> TorrentTile {
        let tile = TorrentTile()
        tile.onPause = { [unowned self] in engine.setPaused([$0.id], !$0.isPaused) }
        tile.onSelect = { [unowned self] torrent, isChecked in
            if isChecked { checked.insert(torrent.id) } else { checked.remove(torrent.id) }
            updateBar()
        }
        return tile
    }

    /// Only beside the list. In a narrow window the details slide over the highlighted tile
    private var highlightedId: String? { isPaneShown && !isNarrow ? details.id : nil }

    func update(_ new: [TorrentInfo]) {
        torrents = new
        isLoaded = true
        wheel.isHidden = true
        empty.isHidden = !new.isEmpty
        checked.formIntersection(new.map(\.id))
        if let id = details.id, !new.contains(where: { $0.id == id }) {
            /* It was removed */
            details.open(nil)
            if isNarrow && isPaneShown { setPane(false, byHand: false) }
        }
        list.update(new.enumerated().map { TileItem(torrent: $1, isLast: $0 == new.count - 1) })
        bar.setTotals(new.reduce(0) { $0 + $1.downloadSpeed }, new.reduce(0) { $0 + $1.uploadSpeed })
        if let id = openLater {
            openLater = nil
            openTorrent(id)
        }
        showDetails()
        settingsPage?.refresh()
        updateBar()
    }

    private func showDetails() { details.update(torrents.first { $0.id == details.id }) }

    private func clicked(_ id: String) {
        if isPaneShown && details.id == id {
            /* The second click closes it, like the button in the bar */
            setPane(false, byHand: true)
        } else {
            show(id)
        }
    }

    private func show(_ id: String) {
        details.open(id)
        showDetails()
        if !isPaneShown { setPane(true, byHand: false) }
        list.refresh()
    }

    /// From a notification
    func openTorrent(_ id: String) {
        if !isLoaded { openLater = id; return }
        guard torrents.contains(where: { $0.id == id }) else { return }
        closeOverlay()
        show(id)
    }

    // MARK: Actions for the checked torrents

    private func selectAll() {
        let all = Set(torrents.map(\.id))
        checked = all.isSubset(of: checked) ? [] : all
        list.refresh()
        updateBar()
    }

    private func showMenu() {
        let ids = Array(checked), canAct = bar.state.isListVisible && !ids.isEmpty
        let priorities: NSMenuItem
        if overlay == nil, let files = details.highlightedFiles {
            let now = files.highlightedPriority
            priorities = NSMenuItem(title: "Set file priority", action: nil, keyEquivalent: "")
            priorities.submenu = NSMenu([("High", FilePriority.high), ("Normal", .normal), ("Low", .low), ("Ignore", .ignore)].map { name, value in
                MenuItem(name, checked: now == value) { files.setHighlightedPriority(value) }
            })
        } else {
            let common = Set(torrents.filter { checked.contains($0.id) }.map(\.priority))
            priorities = NSMenuItem(title: "Set priority", action: nil, keyEquivalent: "")
            priorities.isEnabled = canAct
            priorities.submenu = NSMenu([("High", 1), ("Normal", 0), ("Low", -1)].map { name, value in
                MenuItem(name, checked: common == [value]) { [engine] in engine.setPriority(ids, value) }
            })
        }
        let menu = NSMenu([
            MenuItem("Pause", enabled: canAct) { [engine] in engine.setPaused(ids, true) },
            MenuItem("Resume", enabled: canAct) { [engine] in engine.setPaused(ids, false) },
            priorities,
            MenuItem("Force recheck", enabled: canAct) { [engine] in engine.forceRecheck(ids) },
            MenuItem("Force announce", enabled: canAct) { [engine] in engine.forceAnnounce(ids) },
            MenuItem("Remove torrent", enabled: canAct) { [unowned self] in removeChecked() },
            .separator(),
            MenuItem("Quit GreenRoom") { [unowned self] in onQuit() },
        ])
        let button = bar.menuButton
        menu.popUp(positioning: nil, at: NSPoint(x: button.bounds.width - menu.size.width, y: button.bounds.height - 4), in: button)
    }

    /// Completed torrents leave the list at once and keep their files. Unfinished ones are removed only after a question
    private func removeChecked() {
        let chosen = torrents.filter { checked.contains($0.id) }
        let done = chosen.filter(\.isCompleted).map(\.id), unfinished = chosen.filter { !$0.isCompleted }
        if !done.isEmpty {
            engine.delete(done, withFiles: false)
            checked.subtract(done)
            list.refresh()
            updateBar()
        }
        guard let first = unfinished.first else { return }
        let n = unfinished.count, ids = unfinished.map(\.id)
        var content: [NSView] = [Label(n == 1 ? "“\(first.name)” has not finished downloading." : "\(n) torrents have not finished downloading.",
                                       Theme.body, Theme.text, lines: 6)]
        if !done.isEmpty {
            content.append(Label((done.count == 1 ? "The 1 finished torrent you checked was taken off the list and its files were kept."
                : "The \(done.count) finished torrents you checked were taken off the list and their files were kept.")
                + " This question and the option below are only about the unfinished ones.", Theme.font(14), Theme.secondaryText, lines: 6))
        }
        let data = CheckBox("Also delete downloaded data")
        data.boxCenter = 12
        data.font_ = Theme.body
        data.textColor = Theme.text
        content.append(data)
        show(Dialog(title: "Remove unfinished?", content: content, confirm: "Remove") { [unowned self] in
            engine.delete(ids, withFiles: data.state == .on)
            checked.subtract(ids)
            updateBar()
            return true
        })
    }

    // MARK: Adding

    private func showAddMenu() {
        let menu = NSMenu([
            MenuItem("Create torrent", icon: "edit") { [unowned self] in showCreatePage() },
            MenuItem("Add link", icon: "link") { [unowned self] in showLinkDialog() },
            MenuItem("Open file", icon: "file") { [unowned self] in chooseTorrentFile() },
        ])
        menu.popUp(positioning: nil, at: NSPoint(x: addButton.bounds.width - menu.size.width, y: -menu.size.height - 4), in: addButton)
    }

    private func showLinkDialog() {
        let field = Field(nil)
        if let text = NSPasteboard.general.string(forType: .string), Link.isLikely(text) {
            field.text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        show(Dialog(title: "Enter the infohash value, magnet link, or HTTP/S link", content: [field], confirm: "Add", first: field.input) { [unowned self] in
            if field.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { field.setError("Enter the link"); return false }
            guard let link = Link(field.text) else { field.setError("Invalid link"); return false }
            add(link)
            return true
        })
    }

    private func chooseTorrentFile() {
        guard let window else { return }
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [UTType(filenameExtension: "torrent") ?? .data]
        panel.allowsMultipleSelection = true
        panel.beginSheetModal(for: window) { [weak self] answer in
            if answer == .OK { for url in panel.urls { self?.addFile(url) } }
        }
    }

    func add(_ link: Link) {
        switch link {
        case .magnet(let uri): engine.addMagnet(uri) { [weak self] in self?.answer($0) }
        case .web(let url): engine.addWebLink(url) { [weak self] in self?.answer($0) }
        }
    }

    func addFile(_ url: URL) { engine.addTorrentFile(at: url) { [weak self] in self?.answer($0) } }

    func answer(_ result: Result<String, AddError>, silent: Bool = false) {
        switch result {
        case .success(let name): if !silent { showMessage("Downloading \(name)") }
        case .failure(let error):
            switch error {
            case .alreadyExists: showMessage("Since the torrent already exists they were merged.")
            case .wrongMagnet: showMessage("This magnet link could not be added")
            case .wrongFile: showMessage("Can't add file. Please select a correct torrent file.")
            case .missingFile: showMessage("Can't open the file. It may have been moved or deleted.")
            case .wrongLink: showMessage("Can't add link. It doesn't lead to a torrent file.")
            case .linkFailed: showMessage("Can't download the torrent file. Check the link and your internet connection.")
            case .notRunning: break
            }
        }
    }

    // MARK: In front of the list

    func showMessage(_ text: String, seconds: Double = MessageBar.time) {
        messages.show(text, seconds: seconds)
        needsLayout = true
    }

    func show(_ dialog: Dialog) { dialog.show(in: self) }

    func ask(_ title: String, text: String, confirm: String, _ action: @escaping () -> Void) {
        show(Dialog(title: title, content: [Label(text, Theme.body, Theme.text, lines: 8)], confirm: confirm) {
            action()
            return true
        })
    }

    func chooseFolder(_ title: String, _ current: String, _ action: @escaping (String) -> Void) {
        guard let window else { return }
        let panel = NSOpenPanel()
        panel.message = title
        panel.prompt = "Choose"
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.canCreateDirectories = true
        panel.directoryURL = URL(fileURLWithPath: current)
        panel.beginSheetModal(for: window) { [weak self] answer in
            guard answer == .OK, let url = panel.url else { return }
            /* Asked now, and not when the first download fails */
            if !FileManager.default.isWritableFile(atPath: url.path) {
                self?.showMessage("Nothing can be saved in this folder. Please choose another one.")
                return
            }
            action(url.path)
        }
    }

    private func showOverlay(_ page: OverlayPage) {
        overlay?.removeFromSuperview()
        overlay = page
        addSubview(page, positioned: .above, relativeTo: body_)
        /* What is behind it can't be reached with the keyboard or a screen reader either */
        body_.isHidden = true
        needsLayout = true
        updateBar()
    }

    private func closeOverlay() {
        guard overlay != nil else { return }
        window?.makeFirstResponder(nil)
        overlay?.removeFromSuperview()
        overlay = nil
        settingsPage = nil
        body_.isHidden = false
        needsLayout = true
        /* The tiles aren't updated while they are hidden */
        list.refresh()
        updateBar()
    }

    func toggleSettings() {
        if settingsPage != nil { closeOverlay() } else { showSettings() }
    }

    func showSettings() {
        if settingsPage != nil { return }
        let page = SettingsPage(engine) { [weak self] in self }
        showOverlay(OverlayPage("Settings", page) { [unowned self] in closeOverlay() })
        settingsPage = page
    }

    private func showCreatePage() {
        let page = CreatePage(engine) { [weak self] in self }
        page.onDone = { [unowned self] in closeOverlay() }
        showOverlay(OverlayPage("Create torrent", page) { [unowned self] in closeOverlay() })
    }

    func showAbout() {
        closeOverlay()
        setPane(true, byHand: false)
        details.select(.about)
    }

    /// Escape goes one step back, wherever the keyboard focus is
    private func goBack() -> Bool {
        if let dialog = subviews.last(where: { $0 is Dialog }) as? Dialog { dialog.dismiss() }
        else if overlay != nil { closeOverlay() }
        else if isPaneShown && isNarrow { setPane(false, byHand: true) }
        else { return false }
        return true
    }

    override var acceptsFirstResponder: Bool { true }
}
