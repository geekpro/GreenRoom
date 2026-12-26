import Bridge
import Foundation

/// The engine and all torrents in it. Everything that changes something runs on one thread, `queue`.
final class TorrentSession {
    /// How long "paused" is shown although the engine hasn't confirmed it, in seconds
    private static let minPauseTime = 1.5
    private static let maxPauseTime = 30.0
    private static let stateSaveInterval = 600.0
    private static let firstStateSave = 120.0
    /// The longest wait for files that are being moved or saved when the app ends
    private static let criticalWorkTimeout = 30.0
    private static let trackerGoodbyeTimeout = 5.0

    /// Pause or resume was pressed, but the engine hasn't reported it yet
    private struct PauseRequest { let paused: Bool; let time: Double }

    let queue = DispatchQueue(label: "GreenRoom.rules", qos: .userInitiated)
    let store: Store
    private var settings: SessionSettings
    /// For the tests: values that go to the engine last
    private let overrides: [String: Any]
    private let limitLocalPeers: Bool
    private var engine: GRSession?
    private let tasks = Locked<[String: TorrentDownload]>([:])
    private let snapshots = Locked<[String: TorrentSnapshot]>([:])
    private let pauseRequests = Locked<[String: PauseRequest]>([:])
    private let observers = Locked<[(EngineEvent) -> Void]>([])
    private let listenPort = Locked(-1)
    private let stats = Locked(SessionStats())
    private var uploadOverhead = UploadOverhead()
    private(set) var fastReconnect: FastReconnect!
    /// Torrents that the user has added, in contrast to those of the last session
    private var newTorrents: Set<String> = []
    private var restoreQueue: [String] = []
    /// Files of completed torrents that were removed from the list. They must never be deleted
    private var keptFiles: [String: Set<String>] = [:]
    /// Torrents that are being deleted with their files, so they don't protect each other's files
    private var deletedWithFiles: Set<String> = []
    private var stopCompletion: (() -> Void)?
    private let stopping = Locked(false)

    init(store: Store, settings: SessionSettings, overrides: [String: Any], limitLocalPeers: Bool) {
        self.limitLocalPeers = limitLocalPeers
        self.store = store
        self.settings = settings
        self.overrides = overrides
        fastReconnect = FastReconnect(queue: queue,
                                      isEncryptionRequired: { [unowned self] in self.settings.encryptionRequired },
                                      apply: { [unowned self] in self.apply($0) })
    }

    var isRunning: Bool { !stopping.copy }
    var port: Int { listenPort.copy }
    var sessionStats: SessionStats {
        var result = stats.copy
        result.port = port
        return result
    }

    // MARK: Start and stop

    func start() {
        queue.async { [self] in
            var values = SessionSettings.startValues()
            values.merge(settings.values(uploadAllowance: uploadOverhead.allowance)) { $1 }
            values.merge(overrides) { $1 }
            engine = GRSession(settings: values, dhtState: store.engineState) { [weak self] in self?.receive($0) }
            if limitLocalPeers { engine?.limitLocalPeers() }
            saveStateLater(Self.firstStateSave)
            restoreQueue = store.all.map(\.id)
            restoreNext()
        }
    }

    private func saveStateLater(_ delay: Double) {
        queue.asyncAfter(deadline: .now() + delay) { [weak self] in
            guard let self, self.isRunning, let engine = self.engine else { return }
            /* The known DHT nodes, so the next start finds peers faster */
            self.store.saveEngineState(engine.dhtState())
            self.saveStateLater(Self.stateSaveInterval)
        }
    }

    /// Saves everything, says goodbye to the trackers and calls back when nothing is left
    func stop(_ completion: @escaping () -> Void) {
        queue.async { [self] in
            guard stopCompletion == nil else { return }
            stopCompletion = completion
            stopping.use { $0 = true }
            fastReconnect.stop()
            restoreQueue = []
            for task in tasks.copy.values where !task.hasMissingFiles && task.handle.needsSaveResumeData() {
                task.saveResumeData(force: true)
            }
            queue.asyncAfter(deadline: .now() + Self.criticalWorkTimeout) { [weak self] in self?.finishStop() }
            checkStopped()
        }
    }

    func checkStopped() {
        if stopCompletion != nil && !tasks.copy.values.contains(where: \.isBusy) { finishStop() }
    }

    private func finishStop() {
        guard let engine, let completion = stopCompletion else { return }
        store.saveEngineState(engine.dhtState())
        self.engine = nil
        tasks.use { $0 = [:] }
        snapshots.use { $0 = [:] }
        engine.stop(withTimeout: Self.trackerGoodbyeTimeout)
        store.waitUntilSaved()
        completion()
    }

    // MARK: Who wants to know

    func observe(_ observer: @escaping (EngineEvent) -> Void) { observers.use { $0.append(observer) } }

    func notify(_ event: EngineEvent) { for observer in observers.copy { observer(event) } }

    // MARK: Settings

    var currentSettings: SessionSettings { settings }

    private func apply(_ values: [String: Any]) {
        engine?.applySettings(values.merging(overrides) { $1 })
    }

    func setSettings(_ new: SessionSettings) {
        let required = !settings.encryptionRequired && new.encryptionRequired
        let released = settings.encryptionRequired && !new.encryptionRequired
        settings = new
        /* The engine ignores equal values */
        apply(new.values(uploadAllowance: uploadOverhead.allowance))
        if required {
            /* The engine applies it only to new connections, so close the existing ones */
            for task in tasks.copy.values { task.renewConnections() }
        } else if released {
            /* By itself the engine would call the peers that were refused only after minutes */
            for task in tasks.copy.values { task.reconnect() }
            fastReconnect.allowAll()
        }
    }

    // MARK: Events of the engine

    /// On the engine's own thread, which delivers every event. Only copies the numbers
    private func receive(_ event: GREvent) {
        switch event.type {
        case .stateUpdate:
            let known = Set(tasks.use { $0.keys })
            snapshots.use { all in
                for status in event.statuses where known.contains(status.id) {
                    all[status.id] = TorrentSnapshot(status)
                }
            }
            notify(.updated)
        case .listenSucceeded:
            listenPort.use { $0 = Int(event.port) }
        default:
            queue.async { [self] in handle(event) }
        }
    }

    private func handle(_ event: GREvent) {
        switch event.type {
        case .torrentAdded:
            handleAdded(event)
        case .removed:
            tasks.use { $0.removeValue(forKey: event.id) }?.handleRemoved()
            snapshots.use { $0[event.id] = nil }
            notify(.removed(event.id))
        case .stats:
            stats.use {
                $0.dhtNodes = event.dhtNodes
                $0.downloaded = event.receivedBytes
                $0.uploaded = event.sentBytes
            }
            if uploadOverhead.update(sent: event.sentBytes, payload: event.sentPayloadBytes, time: now()),
               settings.uploadRateLimit > 0 {
                apply(["upload_rate_limit": settings.uploadRateLimit + uploadOverhead.allowance])
            }
        case .sessionError, .listenFailed:
            guard !SessionErrors.isNonCritical(event) else { break }
            let message = SessionErrors.message(event)
            Log.error("Session error: \(message)")
            if !SessionErrors.skip(message) { notify(.sessionError(message)) }
        case .portMapError:
            guard !SessionErrors.isNonCritical(event) else { break }
            Log.info("Router error: \(SessionErrors.message(event))")
            notify(.natError(SessionErrors.message(event)))
        default:
            task(event.id)?.handle(event)
        }
    }

    private func handleAdded(_ event: GREvent) {
        let id = event.id
        guard let handle = event.torrent, store[id] != nil, isRunning else {
            if event.torrent == nil { failRestore(id, event.errorMessage) }
            newTorrents.remove(id)
            restoreNext()
            return
        }
        let task = TorrentDownload(session: self, handle: handle, id: id)
        tasks.use { $0[id] = task }
        let snapshot = TorrentSnapshot(handle.status())
        /* A newer one may have arrived in between */
        snapshots.use { if $0[id] == nil { $0[id] = snapshot } }
        fastReconnect.start()
        handle.setMaxConnections(Int32(SessionSettings.connectionsLimitPerTorrent))
        handle.setMaxUploads(Int32(SessionSettings.uploadsLimitPerTorrent))
        notify(newTorrents.remove(id) != nil ? .added(id) : .loaded(id))
        restoreNext()
    }

    // MARK: The torrents of the last session, one after the other

    private func restoreNext() {
        guard isRunning, !restoreQueue.isEmpty, let engine else { return }
        let id = restoreQueue.removeFirst()
        guard let torrent = store[id], task(id) == nil, !newTorrents.contains(id) else { return restoreNext() }
        /*
         * What was paused by hand stays paused, and everything else goes on. The saved data of the
         * engine can be older than the last click, so only the own list counts
         */
        do {
            if let magnet = torrent.magnet {
                try engine.addMagnet(magnet, id: id, savePath: torrent.downloadPath,
                                     flags: magnetFlags(paused: torrent.manuallyPaused,
                                                        sequential: torrent.sequentialDownload))
            } else if let data = store.resumeData(id) {
                try engine.addResumeData(data, id: id, flags: torrent.manuallyPaused ? .paused : .autoManaged)
            } else {
                throw NSError(domain: App.name, code: 1,
                              userInfo: [NSLocalizedDescriptionKey: "Fast resume data not found"])
            }
        } catch {
            failRestore(id, error.localizedDescription)
            restoreNext()
        }
    }

    private func failRestore(_ id: String, _ message: String) {
        Log.error("Unable to restore \(id): \(message)")
        store.update(id) { $0.error = message }
        notify(.restoreError(id))
    }

    /// Without the queue until it is known what to download
    private func magnetFlags(paused: Bool, sequential: Bool) -> GRFlags {
        var flags: GRFlags = []
        if paused { flags.insert(.paused) }
        if sequential { flags.insert(.sequential) }
        return flags
    }

    // MARK: Adding

    private func known(_ hash: String, _ hashV1: String?) -> Torrent? {
        store[hash] ?? hashV1.flatMap { store[$0] }
    }

    private func newTorrent(_ id: String, name: String, folder: String, magnet: String?) -> Torrent {
        /* The user downloads it again and may want to delete it again */
        keptFiles[id] = nil
        deletedWithFiles.remove(id)
        var torrent = Torrent(id: id, name: name, downloadPath: folder,
                              dateAdded: Int64(Date().timeIntervalSince1970 * 1000))
        torrent.magnet = magnet
        return torrent
    }

    /// Returns the name
    func addMagnet(_ uri: String, folder: String) throws -> String {
        guard let engine, isRunning else { throw AddError.notRunning }
        let magnet: GRMagnet
        do { magnet = try GRMagnet(uri: uri) } catch { throw AddError.wrongMagnet }
        let id = magnet.hashString
        let name = magnet.name.isEmpty ? id : magnet.name
        if let torrent = known(id, magnet.hashV1) {
            merge(torrent.id, trackers: magnet.trackers.map { ($0, 0) }, webSeeds: magnet.webSeeds)
            throw AddError.alreadyExists(torrent.name)
        }
        store.add(newTorrent(id, name: name, folder: folder, magnet: uri))
        newTorrents.insert(id)
        do { try engine.addMagnet(uri, id: id, savePath: folder, flags: []) } catch {
            newTorrents.remove(id)
            store.delete(id)
            throw AddError.wrongMagnet
        }
        return name
    }

    func addTorrentFile(_ data: Data, folder: String) throws -> String {
        guard let engine, isRunning else { throw AddError.notRunning }
        let info: GRInfo
        do { info = try GRInfo(torrentData: data) } catch { throw AddError.wrongFile }
        let id = info.hashString
        if let torrent = known(id, info.hashV1) {
            let tiers = info.trackerTiers.map(\.intValue)
            merge(torrent.id, trackers: info.trackers.enumerated().map { ($1, $0 < tiers.count ? tiers[$0] : 0) },
                  webSeeds: info.webSeeds)
            throw AddError.alreadyExists(torrent.name)
        }
        store.add(newTorrent(id, name: info.name, folder: folder, magnet: nil))
        newTorrents.insert(id)
        do {
            try engine.addTorrentData(data, id: id, savePath: folder, filePriorities: nil, flags: .autoManaged)
        } catch {
            newTorrents.remove(id)
            store.delete(id)
            throw AddError.wrongFile
        }
        return info.name
    }

    /// It keeps its settings and its choice of files, and continues
    private func merge(_ id: String, trackers: [(String, Int)], webSeeds: [String]) {
        guard let task = task(id) else { return }
        task.addTrackers(trackers.map { (url: $0.0, tier: $0.1) }, webSeeds: webSeeds)
        task.resumeManually()
    }

    // MARK: Removing

    func deleteTorrent(_ id: String, withFiles: Bool) {
        guard isRunning else { return }
        guard let task = task(id) else {
            guard let torrent = store[id] else { return }
            /* Not loaded because of an error, but its files may still be there */
            let files = withFiles && !torrent.hasFinished ? savedFiles(id) : [:]
            store.delete(id)
            if !files.isEmpty {
                let unshared = unsharedFiles(id, files)
                store.writer.async { DownloadedFiles.delete(unshared, folder: torrent.downloadPath) }
            }
            notify(.removed(id))
            return
        }
        /* The torrent may have been completed while the user was deciding */
        if snapshot(id)?.finished == true {
            keptFiles[id] = Set(task.files().keys)
            task.remove()
            return
        }
        if !withFiles { return task.remove() }
        deletedWithFiles.insert(id)
        let files = task.files()
        let unshared = unsharedFiles(id, files)
        if unshared.count == files.count {
            task.removeWithAllFiles()
        } else {
            /* Some files belong to another torrent too, so the engine must not delete all of them */
            task.remove(unshared)
        }
    }

    func remove(_ handle: GRTorrent, withFiles: Bool) { engine?.remove(handle, deleteFiles: withFiles) }

    private func savedFiles(_ id: String) -> DownloadedFiles.Files {
        DownloadedFiles.list(store.resumeData(id).flatMap { GRResumeData.filePaths(in: $0) } ?? [])
    }

    /// Files that no other torrent uses
    private func unsharedFiles(_ id: String, _ files: DownloadedFiles.Files) -> DownloadedFiles.Files {
        var result = files
        for other in store.all where other.id != id && !deletedWithFiles.contains(other.id) {
            for key in (task(other.id)?.files() ?? savedFiles(other.id)).keys { result[key] = nil }
        }
        for kept in keptFiles.values { for key in kept { result[key] = nil } }
        return result
    }

    // MARK: Reading. From any thread

    func task(_ id: String) -> TorrentDownload? { tasks.use { $0[id] } }

    var allTasks: [TorrentDownload] { Array(tasks.copy.values) }

    func snapshot(_ id: String) -> TorrentSnapshot? {
        guard let snapshot = snapshots.use({ $0[id] }) else { return nil }
        guard let request = pauseRequests.use({ $0[id] }) else { return snapshot }
        let age = now() - request.time
        if age > Self.maxPauseTime || (age > Self.minPauseTime && snapshot.paused == request.paused) {
            pauseRequests.use { if $0[id]?.time == request.time { $0[id] = nil } }
            return snapshot
        }
        return snapshot.withPaused(request.paused)
    }

    func requestTorrentUpdates() {
        queue.async { [self] in if isRunning { engine?.requestStatusUpdates() } }
    }

    // MARK: Pause, priority, network

    /// From any thread. It is shown at once: the engine can be busy with other work for seconds
    func setPausedManually(_ ids: [String], _ paused: Bool) {
        let request = PauseRequest(paused: paused, time: now())
        let loaded = ids.filter { task($0) != nil }
        pauseRequests.use { all in for id in loaded { all[id] = request } }
        notify(.updated)
        queue.async { [self] in
            for id in ids {
                if let task = task(id) {
                    if paused { task.pauseManually() } else { task.resumeManually() }
                } else {
                    /* Still being loaded. That looks into the list right before it starts */
                    store.update(id) { $0.manuallyPaused = paused }
                }
            }
        }
    }

    func reopenNetworkSockets() { engine?.reopenNetworkSockets() }

    /// Priority of whole torrents: 1 is high, 0 is normal, -1 is low
    func applyPriorities() {
        guard isRunning else { return }
        var queued: [(task: TorrentDownload, position: Int, priority: Int)] = []
        for task in allTasks {
            let priority = store[task.id]?.priority ?? 0
            var connections = SessionSettings.connectionsLimitPerTorrent
            var uploads = SessionSettings.uploadsLimitPerTorrent
            if priority > 0 {
                connections *= 2
                uploads *= 2
            } else if priority < 0 {
                connections = max(5, connections / 4)
                uploads = max(2, uploads / 4)
            }
            task.handle.setMaxConnections(Int32(connections))
            task.handle.setMaxUploads(Int32(uploads))
            let position = Int(task.handle.queuePosition)
            /* Finished torrents have none */
            if position >= 0 { queued.append((task, position, priority)) }
        }
        queued.sort { $0.position < $1.position }
        let wanted = queued.sorted { ($1.priority, $0.position) < ($0.priority, $1.position) }
        if wanted.map(\.position) != queued.map(\.position) {
            for (i, item) in wanted.enumerated() { item.task.handle.queuePosition = Int32(i) }
        }
    }
}
