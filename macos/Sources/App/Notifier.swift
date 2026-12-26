import AppKit
import Engine
import UserNotifications

final class Notifier: NSObject, UNUserNotificationCenterDelegate {
    private let engine: TorrentEngine
    /// Only an app in a bundle has one
    private let center = Bundle.main.bundleIdentifier == nil ? nil : UNUserNotificationCenter.current()
    var onOpen: (String) -> Void = { _ in }

    init(_ engine: TorrentEngine) {
        self.engine = engine
        super.init()
        center?.delegate = self
    }

    func askPermission() { center?.requestAuthorization(options: [.alert, .sound]) { _, error in if let error { Log.error("Notifications: \(error)") } } }

    func finished(_ torrent: Torrent) {
        let sound = engine.settings.finishedSound
        send(id: torrent.id, "Torrent finished", torrent.name, sound: sound, torrent: torrent.id)
        /* The sound doesn't depend on whether notifications are allowed */
        center?.getNotificationSettings { settings in
            if sound && settings.authorizationStatus != .authorized { DispatchQueue.main.async { NSSound(named: "Glass")?.play() } }
        }
    }

    func handle(_ event: EngineEvent) {
        func name(_ id: String) -> String { engine.torrent(id)?.name ?? id }
        switch event {
        case .failed(let id):
            if let error = engine.torrent(id)?.error { send(id: id, name(id), "Error: \(error)") }
        case .metadataLoaded(let id, .freeSpace?):
            send(id: id, name(id), "Error: Not enough free space there to download the selected files.")
        case .moving(let id): send(id: id, name(id), "Please wait while moving \(name(id))…")
        case .moved(let id, let success): send(id: id, name(id), success ? "Torrent moved" : "Error: Could not move torrent")
        case .sessionError(let error): send(id: "session", "Session error", "Error: \(error)")
        case .restoreError(let id): send(id: id, name(id), "Error: Cannot restore torrent from previous session.")
        case .natError(let error): Log.error("NAT error: \(error)")
        default: break
        }
    }

    private func send(id: String, _ title: String, _ text: String, sound: Bool = false, torrent: String? = nil) {
        guard let center else { return }
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = text
        if sound { content.sound = .default }
        if let torrent { content.userInfo = ["torrent": torrent] }
        center.add(UNNotificationRequest(identifier: id, content: content, trigger: nil))
    }

    /// Also while GreenRoom is in front
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler answer: @escaping (UNNotificationPresentationOptions) -> Void) { answer([.banner, .list, .sound]) }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                withCompletionHandler done: @escaping () -> Void) {
        let id = response.notification.request.content.userInfo["torrent"] as? String
        DispatchQueue.main.async {
            NSApp.activate()
            NSApp.windows.first { $0.contentView is MainView }?.makeKeyAndOrderFront(nil)
            if let id { self.onOpen(id) }
        }
        done()
    }
}
