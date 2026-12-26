import AppKit
import Engine
import UniformTypeIdentifiers

/// Makes a new torrent from a file or a folder
final class CreatePage: ScrollingPage {
    private let engine: TorrentEngine
    private let mainView: () -> MainView?
    private var source: URL?
    private let path = Field("File or folder to seeding", editable: false)
    private let skip = Field("Skip files", hint: "Enter filenames separated by \"|\"")
    private let trackers = Field("Tracker URLs", hint: "(Optional) enter one tracker per line in order of priority.", lines: 4)
    private let webSeeds = Field("Web-seed URLs", hint: "(Optional) one per line", lines: 3)
    private let comments = Field("Comments", hint: "(Optional)")
    private let startSeeding = Switch("Start seeding"), isPrivate = Switch("Private torrent")
    private let pieceSize = TextButton("Auto", .outlined), version = TextButton("Hybrid", .outlined)
    private var pieceIndex = 0, versionIndex = 0
    private var create: TextButton!
    private let progress = Label("", Theme.body, Theme.secondaryText)
    private var isBuilding = false
    var onDone: () -> Void = {}

    init(_ engine: TorrentEngine, _ window: @escaping () -> MainView?) {
        self.engine = engine
        mainView = window
        super.init(padding: 16, spacing: 12, maxWidth: 640)
        let buttons = NSStackView(views: [TextButton("Folder", .outlined) { [unowned self] in choose(folder: true) },
                                          TextButton("File", .outlined) { [unowned self] in choose(folder: false) }])
        buttons.spacing = 8
        startSeeding.isOn = true
        func option(_ text: String, _ control: Switch) -> NSView {
            let row = NSStackView(views: [Label(text), NSView(), control])
            row.spacing = 16
            return row
        }
        pieceSize.action_ = { [unowned self] in
            pick(TorrentCreator.pieceSizes.map(Self.name), pieceSize, pieceIndex) { self.pieceIndex = $0 }
        }
        version.action_ = { [unowned self] in pick(["Hybrid", "V1 only", "V2 only"], version, versionIndex) { self.versionIndex = $0 } }
        let sizes = NSStackView(views: [Label("Piece size", Theme.font(13, .medium), Theme.primary), pieceSize,
                                        Label("Torrent version", Theme.font(13, .medium), Theme.primary), version])
        sizes.spacing = 12
        sizes.setCustomSpacing(28, after: pieceSize)
        create = TextButton("Create", .filled) { [unowned self] in build() }
        let last = NSStackView(views: [progress, NSView(), create])
        for view in [path, buttons, option("Start seeding", startSeeding), option("Private torrent", isPrivate), skip, trackers, webSeeds, sizes, comments, last] as [NSView] {
            if view === buttons || view === sizes { column.addArrangedSubview(view) } else { add(view) }
        }
    }

    required init?(coder: NSCoder) { fatalError() }

    private static func name(_ kib: Int) -> String { kib == 0 ? "Auto" : kib < 1024 ? "\(kib) KiB" : "\(kib / 1024) MiB" }

    private func pick(_ names: [String], _ button: TextButton, _ current: Int, _ set: @escaping (Int) -> Void) {
        let menu = NSMenu(names.enumerated().map { i, name in
            MenuItem(name, checked: i == current) {
                button.text = name
                set(i)
            }
        })
        menu.popUp(positioning: menu.items[current], at: NSPoint(x: 0, y: button.bounds.height), in: button)
    }

    private func choose(folder: Bool) {
        if isBuilding { return }
        let panel = NSOpenPanel()
        panel.canChooseFiles = !folder
        panel.canChooseDirectories = folder
        panel.treatsFilePackagesAsDirectories = false
        guard let window = mainView()?.window else { return }
        panel.beginSheetModal(for: window) { [weak self] answer in
            guard answer == .OK, let url = panel.url, let self else { return }
            source = url
            path.text = url.path
            path.setError(nil)
        }
    }

    private func build() {
        guard !isBuilding, let main = mainView(), let sheetParent = main.window else { return }
        guard let source else { path.setError("Select a file or folder to seeding first."); return scrollToTop() }
        let panel = NSSavePanel()
        panel.nameFieldStringValue = source.lastPathComponent + ".torrent"
        panel.allowedContentTypes = [UTType(filenameExtension: "torrent") ?? .data]
        panel.directoryURL = URL(fileURLWithPath: engine.settings.torrentFilesFolder)
        panel.beginSheetModal(for: sheetParent) { [weak self] answer in
            if answer == .OK, let url = panel.url { self?.build(source, url) }
        }
    }

    private func build(_ source: URL, _ target: URL) {
        var creator = TorrentCreator(source: source, target: target)
        creator.pieceSize = TorrentCreator.pieceSizes[pieceIndex]
        creator.version = TorrentCreator.Version(rawValue: versionIndex)!
        creator.isPrivate = isPrivate.isOn
        creator.comment = comments.text
        creator.trackers = trackers.text
        creator.webSeeds = webSeeds.text
        creator.skipFiles = skip.text
        let seed = startSeeding.isOn
        isBuilding = true
        create.isEnabled = false
        progress.set("0%")
        DispatchQueue.global(qos: .userInitiated).async { [weak self, creator] in
            var last = 0
            let result = Result { try creator.build { percent in
                if percent != last {
                    last = percent
                    DispatchQueue.main.async { if self?.isBuilding == true { self?.progress.set("\(percent)%") } }
                }
            } }
            DispatchQueue.main.async { self?.finished(result, creator, seed) }
        }
    }

    private func finished(_ result: Result<Void, Error>, _ creator: TorrentCreator, _ seed: Bool) {
        isBuilding = false
        create.isEnabled = true
        progress.set("")
        let main = mainView()
        switch result {
        case .success:
            main?.showMessage("Torrent saved to \(creator.target.path)")
            if seed { engine.addTorrentFile(at: creator.target, folder: creator.source.deletingLastPathComponent().path) { main?.answer($0, silent: true) } }
            onDone()
        case .failure(let error):
            switch error as? TorrentCreator.Failure {
            case .wrongTracker(let url): trackers.setError("Invalid URL: \(url)")
            case .wrongWebSeed(let url): webSeeds.setError("Invalid URL: \(url)")
            case .empty: main?.showMessage("Could not create torrent. There are no files in it.")
            case .notReadable(let why), .notSaved(let why): main?.showMessage("Could not create torrent: \(why)")
            case nil: main?.showMessage("Could not create torrent")
            }
        }
    }
}
