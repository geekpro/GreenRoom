import AppKit
import Engine

/// All settings on one page. A change works at once
final class SettingsPage: ScrollingPage {
    private let engine: TorrentEngine
    private var settings: Settings { engine.settings }
    private let mainView: () -> MainView?
    private var refreshers: [() -> Void] = []
    private var isFirstInGroup = false
    private var isFirstGroup = true

    init(_ engine: TorrentEngine, _ window: @escaping () -> MainView?) {
        self.engine = engine
        mainView = window
        super.init(padding: 24, spacing: 0, maxWidth: 720)
        let s = engine.settings

        group("Appearance")
        choice("UI mode", ["Auto", "Light", "Dark"], [Settings.UIMode.auto, .light, .dark], { s.uiMode }, { s.uiMode = $0 })
        choice("Torrent list tile size", ["Full", "Half", "Compact"], [Settings.TileSize.full, .half, .compact], { s.tileSize }, { s.tileSize = $0 })
        choice("Update numbers every", ["1 second", "2 seconds", "3 seconds", "5 seconds", "10 seconds"], Settings.refreshIntervals,
               { s.refreshInterval }, { s.refreshInterval = $0 })
        toggle("Show total torrent speeds in the top bar", nil, { s.showTotalSpeeds }, { s.showTotalSpeeds = $0 })

        group("Speed")
        speed("Maximum download speed", { s.maxDownloadSpeed }, { s.maxDownloadSpeed = $0 })
        speed("Maximum upload speed", { s.maxUploadSpeed }, { s.maxUploadSpeed = $0 })

        group("Connection")
        toggle("Random listening port on every start", {
            let port = engine.sessionStats.port
            return port > 0 ? "Current port: \(port) (TCP and UDP)" : "Current port: not connected"
        }, { s.useRandomPort }, { s.useRandomPort = $0 })
        toggle("Require encryption", {
            s.requireEncryption ? "Unencrypted peers are refused, which can mean fewer peers" : "Encrypted connections are tried first"
        }, { s.requireEncryption }, { s.requireEncryption = $0 })
        toggle("Restart stalled downloads automatically", {
            "Asks for new peers after 3 minutes without progress, and reconnects when the network comes back"
        }, { s.stallRecovery }, { s.stallRecovery = $0 })

        group("Folders")
        folder("Downloaded files", { s.downloadFolder }, { s.downloadFolder = $0 })
        folder("Saved .torrent files", { s.torrentFilesFolder }, { s.torrentFilesFolder = $0 })

        group("When downloads finish")
        toggle("Play a sound when a download completes", { "The notification appears either way" }, { s.finishedSound }, { s.finishedSound = $0 })
        toggle("Remove from list when seeding begins", { "Stops seeding and keeps the files" }, { s.removeWhenSeeding }, { s.removeWhenSeeding = $0 })
        toggle("Shut down when all active downloads complete", { "Quits GreenRoom, not the Mac. Paused torrents don't count" },
               { s.shutdownWhenComplete }, { s.shutdownWhenComplete = $0 })

        group("Power")
        toggle("Keep CPU and Wi-Fi awake while transferring", { "The Mac doesn't go to sleep by itself. The display still can" },
               { s.keepAwake }, { s.keepAwake = $0 })
        refresh()
    }

    required init?(coder: NSCoder) { fatalError() }

    /// Also shows the present port, which is known only some time after the start
    func refresh() { refreshers.forEach { $0() } }

    private func group(_ title: String) {
        add(Label(title, Theme.font(14, .semibold), Theme.primary), after: isFirstGroup ? nil : 28)
        isFirstGroup = false
        isFirstInGroup = true
    }

    private func row(_ title: String, _ summary: (() -> String)?, _ control: NSView) {
        if !isFirstInGroup {
            let line = Panel(Theme.line)
            line.heightAnchor.constraint(equalToConstant: 1).isActive = true
            add(line)
        }
        isFirstInGroup = false
        let texts = NSStackView(views: [Label(title, Theme.body, Theme.text, lines: 0)])
        texts.orientation = .vertical
        texts.alignment = .leading
        texts.spacing = 2
        if let summary {
            let label = Label("", Theme.font(14), Theme.secondaryText, lines: 0)
            texts.addArrangedSubview(label)
            refreshers.append { label.set(summary()) }
        }
        let row = NSView()
        for view in [texts, control] {
            view.translatesAutoresizingMaskIntoConstraints = false
            row.addSubview(view)
        }
        control.setContentCompressionResistancePriority(.required, for: .horizontal)
        control.setContentHuggingPriority(.required, for: .horizontal)
        NSLayoutConstraint.activate([
            texts.leadingAnchor.constraint(equalTo: row.leadingAnchor),
            texts.trailingAnchor.constraint(equalTo: control.leadingAnchor, constant: -16),
            texts.topAnchor.constraint(greaterThanOrEqualTo: row.topAnchor, constant: 12),
            texts.centerYAnchor.constraint(equalTo: row.centerYAnchor),
            control.trailingAnchor.constraint(equalTo: row.trailingAnchor),
            control.centerYAnchor.constraint(equalTo: row.centerYAnchor),
            row.heightAnchor.constraint(greaterThanOrEqualToConstant: 64),
        ])
        add(row)
    }

    private func toggle(_ title: String, _ summary: (() -> String)?, _ get: @escaping () -> Bool, _ set: @escaping (Bool) -> Void) {
        let control = Switch(title)
        control.onChange = { [unowned self] in
            set($0)
            refresh()
        }
        refreshers.append { control.isOn = get() }
        row(title, summary, control)
    }

    private func choice<T: Equatable>(_ title: String, _ names: [String], _ values: [T], _ get: @escaping () -> T, _ set: @escaping (T) -> Void) {
        let button = TextButton("", .outlined)
        refreshers.append {
            button.text = values.firstIndex(of: get()).map { names[$0] } ?? ""
            button.setAccessibilityLabel("\(title): \(button.text)")
        }
        button.action_ = { [unowned self, unowned button] in
            let menu = NSMenu(zip(names, values).map { name, value in
                MenuItem(name, checked: value == get()) {
                    set(value)
                    self.refresh()
                }
            })
            menu.popUp(positioning: menu.items.first { $0.state == .on }, at: NSPoint(x: 0, y: button.bounds.height), in: button)
        }
        row(title, nil, button)
    }

    private func speed(_ title: String, _ get: @escaping () -> Int, _ set: @escaping (Int) -> Void) {
        let button = TextButton("", .outlined)
        refreshers.append {
            button.text = get() <= 0 ? "Unlimited" : "\(get() / 1000) kB/s"
            button.setAccessibilityLabel("\(title): \(button.text)")
        }
        button.action_ = { [unowned self] in
            let field = Field(nil, hint: "In kB/s. Leave empty or type 0 for no limit.")
            field.text = get() <= 0 ? "" : "\(get() / 1000)"
            field.onChange = {
                let digits = String(field.text.filter { $0.isASCII && $0.isNumber }.prefix(7))
                if digits != field.text { field.text = digits }
            }
            mainView()?.show(Dialog(title: title, content: [field], confirm: "OK", first: field.input) {
                set(min(Int(field.text) ?? 0, 2_000_000) * 1000)
                self.refresh()
                return true
            })
        }
        row(title, nil, button)
    }

    private func folder(_ title: String, _ get: @escaping () -> String, _ set: @escaping (String) -> Void) {
        let button = TextButton("Choose a folder", .outlined) { [unowned self] in
            mainView()?.chooseFolder(title, get()) {
                set($0)
                self.refresh()
            }
        }
        button.setAccessibilityLabel("Choose a folder: \(title)")
        row(title, { (get() as NSString).abbreviatingWithTildeInPath }, button)
    }
}
