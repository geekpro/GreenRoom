import Bridge
import Foundation

/// What the interface talks to. Nothing here waits for the engine, except the functions whose
/// description says so. Those are for the thread that reads the details of the open torrent.
public final class TorrentEngine {
    private static let priorityDelay = 0.5 /* s */

    public let settings: Settings
    private let store: Store
    private let session: TorrentSession
    private var stallRecovery: StallRecovery!
    private var provider: TorrentInfoProvider!
    private var downloadsCompleted: DownloadsCompletedListener!
    private var priorityChange: DispatchWorkItem?
    private let started = Locked(false)
    /// One after the other, so that they are listed in the order in which they were chosen
    private let files = DispatchQueue(label: "GreenRoom.files", qos: .userInitiated)

    /// All of these are called on the main thread
    public var onList: ([TorrentInfo]) -> Void = { _ in }
    public var onEvent: (EngineEvent) -> Void = { _ in }
    /// Finished for the first time
    public var onFinished: (Torrent) -> Void = { _ in }
    public var onAllCompleted: () -> Void = {}

    /// - Parameters:
    ///   - overrides: values for the engine that the tests need
    ///   - limitLocalPeers: the engine sets no speed limits in the own network. The tests need them
    ///   - minute: shorter in the tests, for the waiting times of the stall recovery
    public init(places: Places = .standard, overrides: [String: Any] = [:], limitLocalPeers: Bool = false, minute: Double = 60) {
        settings = Settings(file: places.settings)
        store = Store(places: places)
        var values = SessionSettings()
        values.downloadRateLimit = settings.maxDownloadSpeed
        values.uploadRateLimit = settings.maxUploadSpeed
        values.encryptionRequired = settings.requireEncryption
        values.port = settings.useRandomPort || settings.fixedPort <= 0
            ? SessionSettings.randomPort() : settings.fixedPort
        session = TorrentSession(store: store, settings: values, overrides: overrides, limitLocalPeers: limitLocalPeers)
        stallRecovery = StallRecovery(session: session, settings: settings, minute: minute)
        downloadsCompleted = DownloadsCompletedListener(session: session) { [weak self] in
            guard let self, self.settings.shutdownWhenComplete else { return }
            Log.info("All downloads are complete")
            DispatchQueue.main.async { self.onAllCompleted() }
        }
        provider = TorrentInfoProvider(
            settings: settings,
            build: { [weak self] in self?.makeList() ?? [] },
            requestUpdates: { [weak self] in self?.session.requestTorrentUpdates() },
            publish: { [weak self] list in DispatchQueue.main.async { self?.onList(list) } })
        store.onChange = { [weak self] in self?.provider.savedDataChanged() }
        session.observe { [weak self] in self?.handle($0) }
        settings.observe { [weak self] key in self?.session.queue.async { self?.handleSetting(key) } }
    }

    // MARK: Start and stop

    public func start() {
        guard started.use({ value -> Bool in defer { value = true }; return !value }) else { return }
        session.start()
        session.queue.async { self.stallRecovery.start() }
        provider.start()
    }

    /// Calls back on any thread when everything is saved and all connections are closed
    public func stop(_ completion: @escaping () -> Void) {
        provider.stop()
        session.queue.async { self.stallRecovery.stop() }
        session.stop(completion)
    }

    /// The Mac has woken up
    public func wake() { session.queue.async { self.stallRecovery.reconnectSoon("Awake again") } }

    // MARK: Events

    private func handle(_ event: EngineEvent) {
        provider.handle(event)
        switch event {
        case .updated:
            return
        case .added(let id):
            changePriorities()
            saveTorrentFile(id)
        case .loaded:
            changePriorities()
        case .metadataLoaded(let id, let error):
            if error == nil { saveTorrentFile(id) }
        case .finished(let id):
            downloadsCompleted.torrentFinished(id)
            handleFinished(id)
        default:
            break
        }
        DispatchQueue.main.async { self.onEvent(event) }
    }

    private func handleFinished(_ id: String) {
        guard let torrent = store[id], !torrent.hasFinished else { return }
        store.update(id) { $0.hasFinished = true }
        DispatchQueue.main.async { self.onFinished(torrent) }
        if settings.removeWhenSeeding {
            /* The files are kept */
            session.queue.async { self.session.deleteTorrent(id, withFiles: false) }
        }
    }

    private func handleSetting(_ key: Settings.Key) {
        guard session.isRunning else { return }
        var values = session.currentSettings
        switch key {
        case .maxDownloadSpeed: values.downloadRateLimit = settings.maxDownloadSpeed
        case .maxUploadSpeed: values.uploadRateLimit = settings.maxUploadSpeed
        case .requireEncryption: values.encryptionRequired = settings.requireEncryption
        case .useRandomPort:
            /* Keep the current port from now on */
            if !settings.useRandomPort { settings.fixedPort = values.port }
            return
        default: return
        }
        session.setSettings(values)
    }

    // MARK: The list

    private func makeList() -> [TorrentInfo] {
        store.all.reversed().map { torrent in
            var info = TorrentInfo(id: torrent.id, name: torrent.name, dateAdded: torrent.dateAdded, error: torrent.error)
            info.priority = torrent.priority
            info.isFinished = torrent.hasFinished
            info.sequentialDownload = torrent.sequentialDownload
            info.firstLastPiecePriority = torrent.firstLastPiecePriority
            guard session.task(torrent.id) != nil, let live = session.snapshot(torrent.id) else { return info }
            info.state = live.state
            info.isFinished = live.finished
            info.progress = live.progress
            info.receivedBytes = live.receivedBytes
            info.uploadedBytes = live.sentBytes
            info.totalBytes = live.totalWanted
            info.downloadSpeed = live.downloadSpeed
            info.uploadSpeed = live.uploadSpeed
            info.eta = live.eta
            info.totalPeers = live.totalPeers
            info.peers = live.connectedPeers
            /* The check runs only every few seconds */
            info.stalled = live.downloadSpeed == 0 && stallRecovery.isStalled(torrent.id)
            info.peerSearch = stallRecovery.search(torrent.id)
            info.waitingForCheck = live.waitingForCheck
            return info
        }
    }

    // MARK: Adding

    /// Starts downloading to the chosen folder at once, without any questions.
    /// Answers on the main thread with the name
    public func addMagnet(_ uri: String, _ answer: @escaping (Result<String, AddError>) -> Void) {
        session.queue.async { [self] in
            reply(answer) { try session.addMagnet(uri, folder: settings.downloadFolder) }
        }
    }

    /// The same for the contents of a .torrent file. If the torrent is already in the list, it keeps
    /// its settings and only gets the trackers of the file
    public func addTorrentFile(_ data: Data, folder: String? = nil,
                               _ answer: @escaping (Result<String, AddError>) -> Void) {
        session.queue.async { [self] in
            reply(answer) {
                if data.count > App.maxTorrentFileSize { throw AddError.wrongFile }
                return try session.addTorrentFile(data, folder: folder ?? settings.downloadFolder)
            }
        }
    }

    public func addTorrentFile(at file: URL, folder: String? = nil,
                               _ answer: @escaping (Result<String, AddError>) -> Void) {
        files.async { [self] in
            do {
                addTorrentFile(try Self.read(file), folder: folder, answer)
            } catch {
                reply(answer) { throw error }
            }
        }
    }

    /// Not a whole movie, if the wrong file was chosen
    private static func read(_ file: URL) throws -> Data {
        guard let handle = try? FileHandle(forReadingFrom: file) else { throw AddError.missingFile }
        defer { try? handle.close() }
        guard let data = try? handle.read(upToCount: App.maxTorrentFileSize + 1) else { throw AddError.wrongFile }
        return data
    }

    public func addWebLink(_ link: String, _ answer: @escaping (Result<String, AddError>) -> Void) {
        LinkFetcher.fetch(link) { [self] result in
            switch result {
            case .success(let data):
                addTorrentFile(data) { answer($0.mapError { $0 == .wrongFile ? .wrongLink : $0 }) }
            case .failure:
                reply(answer) { throw AddError.linkFailed }
            }
        }
    }

    private func reply(_ answer: @escaping (Result<String, AddError>) -> Void, _ action: () throws -> String) {
        let result = Result(catching: action).mapError { ($0 as? AddError) ?? .wrongFile }
        DispatchQueue.main.async { answer(result) }
    }

    // MARK: Changing

    public func setPaused(_ ids: [String], _ paused: Bool) { session.setPausedManually(ids, paused) }

    public func delete(_ ids: [String], withFiles: Bool) {
        session.queue.async { [session] in for id in ids { session.deleteTorrent(id, withFiles: withFiles) } }
    }

    public func forceRecheck(_ ids: [String]) {
        session.queue.async { [session] in for id in ids { session.task(id)?.forceRecheck() } }
    }

    public func forceAnnounce(_ ids: [String]) { stallRecovery.searchPeers(ids) }

    /// 1 is high, 0 is normal, -1 is low
    public func setPriority(_ ids: [String], _ priority: Int) {
        session.queue.async { [self] in
            for id in ids { store.update(id) { $0.priority = priority } }
            session.notify(.updated)
            changePriorities()
        }
    }

    private func changePriorities() {
        session.queue.async { [self] in
            priorityChange?.cancel()
            let item = DispatchWorkItem { [weak self] in self?.session.applyPriorities() }
            priorityChange = item
            session.queue.asyncAfter(deadline: .now() + Self.priorityDelay, execute: item)
        }
    }

    public func setName(_ id: String, _ name: String) {
        session.queue.async { [store] in store.update(id) { $0.name = name } }
    }

    public func setDownloadFolder(_ id: String, _ folder: String) {
        change(id) { $0.setDownloadPath(folder) }
    }

    public func setSequentialDownload(_ id: String, _ enabled: Bool) { change(id) { $0.setSequentialDownload(enabled) } }

    public func setFirstLastPiecePriority(_ id: String, _ enabled: Bool) {
        change(id) { $0.setFirstLastPiecePriority(enabled) }
    }

    /// The key is the number of the file
    public func setFilePriorities(_ id: String, _ changes: [Int: FilePriority]) {
        change(id) { $0.setFilePriorities(changes) }
    }

    public func deleteTrackers(_ id: String, _ urls: Set<String>) { change(id) { $0.deleteTrackers(urls) } }

    private func change(_ id: String, _ action: @escaping (TorrentDownload) -> Void) {
        session.queue.async { [session] in if let task = session.task(id) { action(task) } }
    }

    // MARK: Reading

    public func torrent(_ id: String) -> Torrent? { store[id] }

    public var sessionStats: SessionStats { session.sessionStats }

    /// The folder has to exist for the answer. Waits for the disk
    public static func freeSpace(_ folder: String) -> Int64? { TorrentDownload.freeSpace(folder) }

    /// Waits for the engine. Nil without metadata
    public func metaInfo(_ id: String) -> MetaInfo? { session.task(id)?.info.map(MetaInfo.init) }

    /// Waits for the engine
    public func advancedInfo(_ id: String) -> AdvancedTorrentInfo? { session.task(id)?.advancedInfo() }

    /// Waits for the engine. One for each entry, also for the fillers
    public func filePriorities(_ id: String) -> [FilePriority] { session.task(id)?.filePriorities ?? [] }

    /// Waits for the engine
    public func trackers(_ id: String) -> [TrackerInfo]? { session.task(id)?.trackers() }

    /// Waits for the engine
    public func peers(_ id: String) -> [PeerInfo]? { session.task(id)?.peers() }

    // MARK: Copies of .torrent files

    private func saveTorrentFile(_ id: String) {
        session.queue.async { [self] in
            guard let task = session.task(id), let torrent = store[id] else { return }
            let folder = URL(fileURLWithPath: settings.torrentFilesFolder)
            /* A magnet has nothing to save until its metadata arrives */
            task.getTorrentFile { data in
                guard let data else { return }
                do { try Self.save(data, id: id, name: torrent.name, in: folder) } catch {
                    Log.error("The .torrent file was not saved: \(error)")
                }
            }
        }
    }

    static func save(_ data: Data, id: String, name: String, in folder: URL) throws {
        let clean = fileName(name)
        var file = folder.appendingPathComponent(clean + ".torrent")
        if let existing = try? read(file) {
            let hash = (try? GRInfo(torrentData: existing))?.hashString
            if hash == id { return }
            /* Never replace a saved file of another torrent that has the same name */
            file = folder.appendingPathComponent("\(clean) (\(id.prefix(8))).torrent")
        }
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try data.write(to: file, options: .atomic)
    }

    /// A name can contain anything, but a file name can't
    static func fileName(_ name: String) -> String {
        var clean = name.map { "/:\0\n\r".contains($0) ? "_" : $0 }.reduce(into: "") { $0.append($1) }
        while clean.hasPrefix(".") { clean.removeFirst() }
        while clean.utf8.count > 220 { clean.removeLast() }
        return clean.isEmpty ? "torrent" : clean
    }
}
