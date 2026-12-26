import Foundation
import Network

/// Gets downloads going again that make no progress, and reconnects when the network comes back
/// or the Mac wakes up.
///
/// Everything runs on the thread of the rules. Paused, queued, checked and finished torrents are
/// never touched, and nothing is rechecked.
final class StallRecovery {
    /* Seconds */
    private static let checkInterval = 5.0
    private static let savePeersInterval = 60.0
    /// Wi-Fi reports itself as connected slightly before it really works
    private static let networkSettleTime = 3.0
    /// The first attempt after 3 minutes without progress, then less and less often
    private static let retryAfterMinutes = [3.0, 5, 10, 20, 30]
    private static let searchCheckInterval = 1.0
    private static let minSearchTime = 4.0
    private static let maxSearchTime = 30.0
    /// How long the result stays, if the torrent isn't stalled
    private static let resultTime = 15.0

    private struct Search {
        let startTime = now()
        var state = PeerSearch.searching
        var doneTime = 0.0
    }

    private struct Watch {
        var arrivedBytes: Int64 = -1
        var nextRetry = 0.0
        var nextSavePeers = 0.0
        var attempts = 0
    }

    private let session: TorrentSession
    private let settings: Settings
    /// Shorter in the tests
    private let minute: Double
    private var watched: [String: Watch] = [:]
    private let stalled = Locked<Set<String>>([])
    private let searches = Locked<[String: Search]>([:])
    private var timers: [DispatchSourceTimer] = []
    private let monitor = NWPathMonitor()
    /// Nil without a network
    private var currentNetwork: String?
    /// False until the first network is known: the engine has just connected through it by itself
    private var networkKnown = false
    /// Of several events in a row only the last one counts
    private var networkChange = 0

    init(session: TorrentSession, settings: Settings, minute: Double) {
        self.session = session
        self.settings = settings
        self.minute = minute
    }

    // MARK: From any thread

    func isStalled(_ id: String) -> Bool { stalled.use { $0.contains(id) } }

    func search(_ id: String) -> PeerSearch { searches.use { $0[id]?.state ?? .none } }

    /// Asks the trackers and DHT for peers now. Trackers that were asked a moment ago are asked as soon
    /// as they allow it
    func searchPeers(_ ids: [String]) {
        for id in ids { showSearch(id) }
        session.notify(.updated)
        session.queue.async { [session] in for id in ids { session.task(id)?.requestTrackerAnnounce() } }
    }

    // MARK: On the thread of the rules

    private func showSearch(_ id: String) { searches.use { $0[id] = Search() } }

    func start() {
        addTimer(Self.checkInterval) { $0.check() }
        addTimer(Self.searchCheckInterval) { $0.updateSearches() }
        monitor.pathUpdateHandler = { [weak self] in self?.handleNetwork($0) }
        monitor.start(queue: session.queue)
    }

    private func addTimer(_ interval: Double, _ action: @escaping (StallRecovery) -> Void) {
        let timer = DispatchSource.makeTimerSource(queue: session.queue)
        timer.schedule(deadline: .now() + interval, repeating: interval, leeway: .milliseconds(100))
        timer.setEventHandler { [weak self] in if let self { action(self) } }
        timer.resume()
        timers.append(timer)
    }

    func stop() {
        monitor.cancel()
        for timer in timers { timer.cancel() }
        timers = []
        networkChange += 1
        stalled.use { $0 = [] }
        searches.use { $0 = [:] }
    }

    private func handleNetwork(_ path: NWPath) {
        guard path.status == .satisfied else {
            Log.info("Network lost")
            networkKnown = true
            currentNetwork = nil
            return
        }
        let network = (path.availableInterfaces.first?.name ?? "?") + " "
            + path.gateways.map { "\($0)" }.sorted().joined(separator: " ")
        let isFirst = !networkKnown
        let isSame = network == currentNetwork
        networkKnown = true
        currentNetwork = network
        if !isFirst && !isSame { reconnectSoon("New network") }
    }

    /// Also when the Mac has woken up: all connections are dead then, but the network can be the same
    func reconnectSoon(_ reason: String) {
        networkChange += 1
        let change = networkChange
        session.queue.asyncAfter(deadline: .now() + Self.networkSettleTime) { [weak self] in
            guard let self, change == self.networkChange else { return }
            if self.networkKnown && self.currentNetwork == nil { return } /* Its return takes care of it */
            Log.info("\(reason), reconnecting")
            self.reconnectAll()
        }
    }

    private func reconnectAll() {
        guard settings.stallRecovery, session.isRunning else { return }
        session.reopenNetworkSockets()
        let time = now()
        for task in session.allTasks {
            switch session.snapshot(task.id)?.state {
            case .downloading, .downloadingMetadata, .seeding:
                task.reconnect()
                if watched[task.id] != nil {
                    /* Start over: earlier attempts failed because there was no network */
                    watched[task.id]?.attempts = 0
                    watched[task.id]?.nextRetry = time + retryDelay(0)
                }
            default:
                break
            }
        }
    }

    private func updateSearches() {
        let time = now()
        var changed = false
        for (id, search) in searches.copy {
            guard let task = session.task(id), let snapshot = session.snapshot(id), !snapshot.paused else {
                searches.use { $0[id] = nil }
                changed = true
                continue
            }
            if search.state != .searching {
                if time - search.doneTime > Self.resultTime && !isStalled(id) {
                    searches.use { $0[id] = nil }
                    changed = true
                }
            } else if time - search.startTime >= Self.minSearchTime {
                let trackers = task.trackers()
                if trackers.contains(where: { $0.status == .updating }) && time - search.startTime < Self.maxSearchTime {
                    continue
                }
                let answered = trackers.contains { $0.status == .working }
                searches.use {
                    $0[id]?.doneTime = time
                    $0[id]?.state = snapshot.totalPeers > 0 ? .peersFound : answered ? .noPeers : .noAnswer
                }
                changed = true
            }
        }
        if changed { session.notify(.updated) }
    }

    private func check() {
        guard settings.stallRecovery, session.isRunning else {
            watched = [:]
            stalled.use { $0 = [] }
            return
        }
        let time = now()
        var existing: Set<String> = []
        for task in session.allTasks {
            guard let snapshot = session.snapshot(task.id),
                  snapshot.state == .downloading || snapshot.state == .downloadingMetadata else { continue }
            existing.insert(task.id)
            check(task, snapshot, time)
        }
        /* Paused, finished or removed. When resumed, the time starts from the beginning */
        watched = watched.filter { existing.contains($0.key) }
        stalled.use { $0.formIntersection(existing) }
    }

    private func check(_ task: TorrentDownload, _ snapshot: TorrentSnapshot, _ time: Double) {
        let id = task.id
        var watch = watched[id] ?? Watch()
        defer { watched[id] = watch }
        /* The torrent was loaded again and counts from zero */
        if snapshot.arrivedBytes < watch.arrivedBytes { watch.arrivedBytes = -1 }
        if snapshot.arrivedBytes > watch.arrivedBytes {
            watch.arrivedBytes = snapshot.arrivedBytes
            watch.attempts = 0
            watch.nextRetry = time + retryDelay(0)
            if stalled.use({ $0.remove(id) }) != nil {
                searches.use { $0[id] = nil }
                Log.info("\(id) continues")
            }
            if time >= watch.nextSavePeers && snapshot.connectedPeers > 0 {
                watch.nextSavePeers = time + Self.savePeersInterval
                task.rememberPeers()
            }
        } else if time >= watch.nextRetry {
            stalled.use { _ = $0.insert(id) }
            watch.attempts += 1
            watch.nextRetry = time + retryDelay(watch.attempts)
            if networkKnown && currentNetwork == nil {
                Log.info("\(id) is stalled, but there is no network")
                return
            }
            Log.info("\(id) is stalled, attempt \(watch.attempts)")
            showSearch(id)
            task.reconnect()
        }
    }

    private func retryDelay(_ attempts: Int) -> Double {
        Self.retryAfterMinutes[min(attempts, Self.retryAfterMinutes.count - 1)] * minute
    }
}
