import AppKit
import Engine
import UniformTypeIdentifiers

final class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate {
    /// If the engine doesn't answer anymore, quitting still works
    private static let maxStopTime = 10.0
    private let engine: TorrentEngine
    /// With a data folder of its own. Only for tests
    private let isTest: Bool
    private var window: NSWindow!
    private var main: MainView!
    private var power: KeepAwake!
    private var notifier: Notifier!
    private var isQuitting = false
    /// Opened again while it was still quitting, perhaps with links or files
    private var openAgain: [URL]?

    init(_ engine: TorrentEngine, isTest: Bool) {
        self.engine = engine
        self.isTest = isTest
    }

    // MARK: Start

    /// Links and files that have opened the app arrive between this and "did finish"
    func applicationWillFinishLaunching(_ notification: Notification) {
        /* Nothing starts at login, and nothing old is opened again */
        NSApp.disableRelaunchOnLogin()
        NSWindow.allowsAutomaticWindowTabbing = false
        NSApp.mainMenu = makeMenu()
        power = KeepAwake(engine.settings)
        notifier = Notifier(engine)
        makeWindow()
        notifier.onOpen = { [unowned self] in main.openTorrent($0) }
        engine.onList = { [unowned self] in
            if isQuitting { return }
            main.update($0)
            power.update($0)
        }
        engine.onEvent = { [unowned self] in if !isQuitting { notifier.handle($0) } }
        engine.onFinished = { [unowned self] in notifier.finished($0) }
        engine.onAllCompleted = { Self.onRunLoop { NSApp.terminate(nil) } }
        engine.settings.observe { [weak self] key in if key == .uiMode { DispatchQueue.main.async { self?.applyUIMode() } } }
        NSWorkspace.shared.notificationCenter.addObserver(forName: NSWorkspace.didWakeNotification, object: nil, queue: .main) { [engine] _ in
            engine.wake()
        }
        engine.start()
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        window.makeKeyAndOrderFront(nil)
        NSApp.activate()
        if !isTest { askAtFirstStart() }
    }

    private func makeWindow() {
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1100, height: 720),
                          styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        window.title = App.name
        window.titlebarAppearsTransparent = true
        window.backgroundColor = Theme.bar
        window.isReleasedWhenClosed = false
        window.isRestorable = false
        window.collectionBehavior = .fullScreenPrimary
        window.contentMinSize = NSSize(width: 380, height: 420)
        window.delegate = self
        main = MainView(engine)
        main.onQuit = { NSApp.terminate(nil) }
        window.contentView = main
        window.center()
        if !isTest { window.setFrameAutosaveName("Main") }
        applyUIMode()
        main.layoutSubtreeIfNeeded()
        main.restorePane()
        window.initialFirstResponder = main
    }

    private func applyUIMode() {
        switch engine.settings.uiMode {
        case .auto: NSApp.appearance = nil
        case .light: NSApp.appearance = NSAppearance(named: .aqua)
        case .dark: NSApp.appearance = NSAppearance(named: .darkAqua)
        }
    }

    // MARK: Questions at the first start

    private func askAtFirstStart() {
        let settings = engine.settings
        /* On the disk image, or before macOS has let it out of quarantine, this isn't its final place */
        let path = Bundle.main.bundlePath
        let isInPlace = path.hasSuffix(".app") && !path.hasPrefix("/Volumes/") && !path.contains("/AppTranslocation/")
        if !settings.askedForLinks && isInPlace {
            let dialog = Dialog(title: "Open torrents with GreenRoom?", content: [Label(
                "GreenRoom can become the default app for magnet links and .torrent files on this Mac. A click on one of them then starts the download here at once.\n\nIf you choose Not now, everything stays as it is. The + button adds links and files either way. macOS may ask you to confirm.",
                Theme.body, Theme.text, lines: 0)], confirm: "Use GreenRoom", cancelTitle: "Not now", onCancel: { [unowned self] in
                    settings.askedForLinks = true
                    askForNotifications()
                }, onConfirm: { [unowned self] in
                    settings.askedForLinks = true
                    becomeDefault()
                    askForNotifications()
                    return true
                })
            main.show(dialog)
        } else {
            askForNotifications()
        }
    }

    private func askForNotifications() {
        let settings = engine.settings
        if settings.askedForNotifications { return }
        main.show(Dialog(title: "Tell you when a download is finished?", content: [Label(
            "GreenRoom shows a notification when a download completes or has a problem. macOS asks for your permission next. Choose Allow there.",
            Theme.body, Theme.text, lines: 0)], confirm: "Continue", cancelTitle: "Not now", onCancel: { settings.askedForNotifications = true },
            onConfirm: { [unowned self] in
                settings.askedForNotifications = true
                notifier.askPermission()
                return true
            }))
    }

    private func becomeDefault() {
        let app = Bundle.main.bundleURL
        func done(_ error: Error?) {
            guard let error else { return }
            Log.error("Default app: \(error)")
            DispatchQueue.main.async { self.main.showMessage("GreenRoom could not become the default app: \(error.localizedDescription)") }
        }
        NSWorkspace.shared.setDefaultApplication(at: app, toOpenURLsWithScheme: "magnet", completion: done)
        if let type = UTType(filenameExtension: "torrent") { NSWorkspace.shared.setDefaultApplication(at: app, toOpen: type, completion: done) }
    }

    // MARK: Links and files

    /// Each one is used once, now. Nothing is kept for later
    func application(_ application: NSApplication, open urls: [URL]) {
        if isQuitting {
            openAgain = (openAgain ?? []) + urls
            return
        }
        for url in urls {
            if url.isFileURL { main.addFile(url) } else if let link = Link(url.absoluteString) { main.add(link) }
        }
        window.makeKeyAndOrderFront(nil)
    }

    // MARK: Quit

    /// The red button, from every screen
    func windowShouldClose(_ sender: NSWindow) -> Bool {
        NSApp.terminate(nil)
        return false
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        if isQuitting { return .terminateLater }
        isQuitting = true
        /* Gone at once. Saving and saying goodbye to the trackers happens behind it */
        for window in NSApp.windows { window.orderOut(nil) }
        power.stop()
        var isDone = false
        func finish() {
            Self.onRunLoop {
                if isDone { return }
                isDone = true
                self.startAgain()
                NSApp.reply(toApplicationShouldTerminate: true)
            }
        }
        engine.stop(finish)
        DispatchQueue.global().asyncAfter(deadline: .now() + Self.maxStopTime) {
            Log.error("The engine didn't stop in time")
            finish()
        }
        return .terminateLater
    }

    /// Quitting must not depend on the main queue. "terminate" waits inside itself for the reply, and when it was called from the
    /// main queue, nothing else in that queue runs until it returns. The reply would never come (1.1.1 stayed open like that)
    private static func onRunLoop(_ action: @escaping () -> Void) {
        RunLoop.main.perform(inModes: [.common, .default, .modalPanel, .eventTracking], block: action)
        CFRunLoopWakeUp(CFRunLoopGetMain())
    }

    /// macOS only tells the old process about it, and it is about to end. So a new one starts right after that
    private func startAgain() {
        guard let urls = openAgain, !isTest else { return }
        let waiter = Process()
        waiter.executableURL = URL(fileURLWithPath: "/bin/sh")
        waiter.arguments = ["-c", "for i in $(seq 100); do kill -0 $0 2>/dev/null || break; sleep 0.1; done; exec /usr/bin/open -a \"$@\"",
                            String(ProcessInfo.processInfo.processIdentifier), Bundle.main.bundlePath] + urls.map(\.absoluteString)
        do { try waiter.run() } catch { Log.error("Start again: \(error)") }
    }

    func applicationSupportsSecureRestorableState(_ app: NSApplication) -> Bool { true }
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        if isQuitting {
            openAgain = openAgain ?? []
        } else {
            window.deminiaturize(nil)
            window.makeKeyAndOrderFront(nil)
        }
        return false
    }

    // MARK: Menus

    private func makeMenu() -> NSMenu {
        func item(_ title: String, _ action: Selector?, _ key: String, _ modifiers: NSEvent.ModifierFlags = .command, target: AnyObject? = nil) -> NSMenuItem {
            let item = NSMenuItem(title: title, action: action, keyEquivalent: key)
            item.keyEquivalentModifierMask = modifiers
            item.target = target
            return item
        }
        func menu(_ title: String, _ items: [NSMenuItem]) -> NSMenuItem {
            let entry = NSMenuItem(), menu = NSMenu(title: title)
            menu.items = items
            entry.submenu = menu
            return entry
        }
        let windowMenu = menu("Window", [
            item("Minimize", #selector(NSWindow.performMiniaturize(_:)), "m"),
            item("Zoom", #selector(NSWindow.performZoom(_:)), ""),
            item("Close", #selector(NSWindow.performClose(_:)), "w"),
        ])
        let bar = NSMenu()
        bar.items = [
            menu(App.name, [
                item("About GreenRoom", #selector(showAbout), "", target: self), .separator(),
                item("Settings…", #selector(showSettings), ",", target: self), .separator(),
                item("Hide GreenRoom", #selector(NSApplication.hide(_:)), "h"),
                item("Hide Others", #selector(NSApplication.hideOtherApplications(_:)), "h", [.command, .option]),
                item("Show All", #selector(NSApplication.unhideAllApplications(_:)), ""), .separator(),
                item("Quit GreenRoom", #selector(NSApplication.terminate(_:)), "q"),
            ]),
            menu("Edit", [
                item("Undo", Selector(("undo:")), "z"), item("Redo", Selector(("redo:")), "z", [.command, .shift]), .separator(),
                item("Cut", #selector(NSText.cut(_:)), "x"), item("Copy", #selector(NSText.copy(_:)), "c"),
                item("Paste", #selector(NSText.paste(_:)), "v"), item("Select All", #selector(NSText.selectAll(_:)), "a"),
            ]),
            windowMenu,
        ]
        NSApp.windowsMenu = windowMenu.submenu
        return bar
    }

    @objc private func showAbout() { window.makeKeyAndOrderFront(nil); main.showAbout() }
    @objc private func showSettings() { window.makeKeyAndOrderFront(nil); main.showSettings() }
}
