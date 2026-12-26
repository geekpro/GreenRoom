import Foundation

/// The list for the interface.
///
/// It's built on a thread of its own at the user's refresh interval, from values that the engine
/// pushes for all torrents at once. Nothing here waits for the engine, so a busy engine can't freeze
/// the interface and a busy interface can't delay the engine.
final class TorrentInfoProvider {
    /// Changes like pause or remove are shown almost at once, but bursts are merged into one update
    private static let eventUpdateDelay = 0.15 /* s */

    private let queue = DispatchQueue(label: "GreenRoom.list", qos: .userInitiated)
    private let settings: Settings
    private let build: () -> [TorrentInfo]
    private let requestUpdates: () -> Void
    private let publish: ([TorrentInfo]) -> Void
    private let scheduled = Locked(false)
    private var last: [TorrentInfo]?
    private var lastTime = 0.0
    private var stopped = false

    init(settings: Settings, build: @escaping () -> [TorrentInfo], requestUpdates: @escaping () -> Void,
         publish: @escaping ([TorrentInfo]) -> Void) {
        self.settings = settings
        self.build = build
        self.requestUpdates = requestUpdates
        self.publish = publish
    }

    func start() {
        schedule(0)
        queue.async { self.tick() }
    }

    func stop() { queue.async { self.stopped = true } }

    func handle(_ event: EngineEvent) {
        switch event {
        case .updated:
            schedule(0)
        case .added, .loaded, .removed, .stateChanged, .paused, .resumed, .restoreError, .failed:
            requestUpdates()
            schedule(Self.eventUpdateDelay)
        default:
            break
        }
    }

    func savedDataChanged() { schedule(Self.eventUpdateDelay) }

    private func tick() {
        if stopped { return }
        requestUpdates()
        /* Read again each time to apply a changed setting at once */
        queue.asyncAfter(deadline: .now() + Double(settings.refreshInterval) / 1000) { self.tick() }
    }

    private func schedule(_ delay: Double) {
        let isFirst = scheduled.use { value -> Bool in
            defer { value = true }
            return !value
        }
        if isFirst { queue.asyncAfter(deadline: .now() + delay) { self.update() } }
    }

    private func update() {
        scheduled.use { $0 = false }
        if stopped { return }
        let list = build()
        let time = now()
        /* Between two updates only show real changes: added, removed, paused... */
        let isDue = time - lastTime >= Double(settings.refreshInterval) * 0.75 / 1000
        let changed: Bool
        if let last {
            changed = isDue ? list != last
                : list.count != last.count || !zip(list, last).allSatisfy { $0.hasSameState(as: $1) }
        } else {
            changed = true
        }
        if changed {
            last = list
            lastTime = time
            publish(list)
        }
    }
}
