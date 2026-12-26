import Bridge
import Foundation

/// One torrent. Everything that changes something runs on the thread of the rules. What only reads
/// can be called from any thread except the main thread, because it waits for the engine.
final class TorrentDownload {
    /// Resume data isn't saved more often than this, unless something important happened
    private static let saveInterval = 10.0
    private static let maxKnownPeers = 100
    private static let maxRatio = 9999.0

    private struct KnownPeer: Hashable { let ip: String; let port: Int }

    let id: String
    let handle: GRTorrent
    private unowned let session: TorrentSession
    private var store: Store { session.store }

    private var lastSave = -Double.infinity
    private var savesInProgress = 0
    private(set) var isMoving = false
    private var knownPeers: [KnownPeer] = []
    private var resumeDataRejected = false
    private(set) var hasMissingFiles = false
    private var recheckAsked = false
    private var wasFinished = false
    private var hasFirstLastPiecePriority = false
    private var filesToDelete: (files: DownloadedFiles.Files, folder: String)?
    private var torrentFileRequests: [(Data?) -> Void] = []
    /// Reading these from the engine waits, and they rarely change
    private let cachedInfo = Locked<GRInfo?>(nil)
    private let cachedPriorities = Locked<[FilePriority]?>(nil)
    private let firstLast = Locked(false)

    /// Something that must be complete before the app ends
    var isBusy: Bool { savesInProgress > 0 || isMoving }

    init(session: TorrentSession, handle: GRTorrent, id: String) {
        self.session = session
        self.handle = handle
        self.id = id
        if let torrent = session.store[id] {
            hasFirstLastPiecePriority = torrent.firstLastPiecePriority
            firstLast.use { $0 = torrent.firstLastPiecePriority }
            if hasFirstLastPiecePriority { applyFirstLastPiecePriority(true) }
        }
        /* After it was added */
        if handle.needsSaveResumeData() { saveResumeData(force: true) }
    }

    // MARK: Events

    func handle(_ event: GREvent) {
        switch event.type {
        case .stateChanged:
            handleStateChanged(event.state)
            session.notify(.stateChanged(id))
        case .finished:
            hasMissingFiles = false
            session.notify(.finished(id))
            saveResumeData(force: true)
        case .paused:
            session.notify(.paused(id))
        case .resumed:
            store.update(id) { $0.error = nil }
            session.notify(.resumed(id))
        case .resumeData:
            if let data = event.resumeData { write(data) } else { savesInProgress = max(0, savesInProgress - 1) }
        case .resumeDataFailed:
            savesInProgress = max(0, savesInProgress - 1)
            answerTorrentFileRequests(nil)
            session.checkStopped()
        case .storageMoved, .storageMoveFailed:
            handleMoved(event.type == .storageMoved)
        case .pieceFinished:
            saveResumeData(force: false)
        case .metadataReceived:
            cachedPriorities.use { $0 = nil }
            handleMetadata()
            /* If it was chosen when there was no metadata yet */
            if hasFirstLastPiecePriority { applyFirstLastPiecePriority(true) }
            saveResumeData(force: true)
        case .checked:
            handleChecked()
        case .torrentError, .metadataFailed, .fileError, .resumeRejected:
            handleError(event)
        default:
            break
        }
    }

    /// A finished torrent has something to download again: a file was damaged,
    /// or one that was skipped is wanted now. Its peers are gone by then
    private func handleStateChanged(_ state: GRState) {
        if state == .finished || state == .seeding {
            wasFinished = true
        } else if state == .downloading && wasFinished {
            wasFinished = false
            if !handle.status().isFinished { reconnect() }
        }
    }

    private func handleChecked() {
        let asked = recheckAsked
        recheckAsked = false
        if asked || (resumeDataRejected && !hasMissingFiles) { saveResumeData(force: true) }
        if asked {
            /* The engine hung up on all peers for the check and would wait a minute to call them again */
            reconnect()
        }
    }

    private func handleError(_ event: GREvent) {
        let file = (event.fileName as NSString).lastPathComponent
        var message: String?
        var isNonCritical = false
        if event.type == .resumeRejected {
            resumeDataRejected = true
            if event.isFileSizeMismatch { hasMissingFiles = true }
        }
        if event.errorCode != 0 {
            let text = SessionErrors.message(event)
            switch event.type {
            case .torrentError:
                message = file.isEmpty ? text : "[\(file)] \(text)"
                isNonCritical = SessionErrors.isNonCritical(event)
            case .fileError:
                message = "[\(event.operation)][\(file)] \(text)"
                isNonCritical = SessionErrors.isNonCritical(event)
            case .resumeRejected:
                message = event.isFileSizeMismatch
                    ? "file sizes mismatch" : "fast resume data was rejected, reason: \(text)"
            default:
                message = text
            }
        }
        if let message {
            Log.error("Torrent \(id): \(message)")
            if isNonCritical {
                resume()
                return
            }
            store.update(id) { $0.error = message }
            pause()
        }
        session.notify(.failed(id))
    }

    private func handleMetadata() {
        guard let info = info, let torrent = store[id] else { return }
        var error: MetadataError?
        /* Only if it still has no name of its own */
        let needsName = torrent.name.isEmpty || torrent.name.lowercased() == id
        if let free = Self.freeSpace(torrent.downloadPath), free < info.totalSize {
            error = .freeSpace
            pause()
        }
        store.update(id) {
            $0.magnet = nil
            if needsName { $0.name = info.name }
            if error != nil { $0.error = "Not enough free space" }
        }
        if error == nil && store[id]?.manuallyPaused == false {
            /* Magnets skip the queue until it is known what to download */
            handle.setFlags(.autoManaged)
        }
        session.notify(.metadataLoaded(id, error))
        if error != nil { session.notify(.failed(id)) }
    }

    static func freeSpace(_ folder: String) -> Int64? {
        let url = URL(fileURLWithPath: folder)
        let values = try? url.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey, .volumeAvailableCapacityKey])
        /* The first one counts what macOS can clear by itself, but is 0 on many external disks */
        if let important = values?.volumeAvailableCapacityForImportantUsage, important > 0 { return important }
        return values?.volumeAvailableCapacity.map(Int64.init)
    }

    /// The engine has let go of it
    func handleRemoved() {
        if let (files, folder) = filesToDelete {
            store.writer.async { DownloadedFiles.delete(files, folder: folder) }
        }
        answerTorrentFileRequests(nil)
        savesInProgress = 0
        isMoving = false
    }

    // MARK: Saving

    func saveResumeData(force: Bool) {
        let time = now()
        guard force || time - lastSave >= Self.saveInterval, handle.isValid else { return }
        lastSave = time
        savesInProgress += 1
        handle.saveResumeData()
    }

    private func write(_ data: GRResumeData) {
        let requests = torrentFileRequests
        torrentFileRequests = []
        store.writer.async { [id, store, weak session, weak self] in
            store.writeResumeData(id, data.data())
            if !requests.isEmpty {
                let file = data.torrentFile()
                for request in requests { request(file) }
            }
            session?.queue.async {
                guard let self else { return }
                self.savesInProgress = max(0, self.savesInProgress - 1)
                session?.checkStopped()
            }
        }
    }

    /// The .torrent file, also for what came from a magnet link. Nil without metadata.
    /// The answer comes on the writer's thread
    func getTorrentFile(_ answer: @escaping (Data?) -> Void) {
        guard hasMetadata, handle.isValid else { return answer(nil) }
        torrentFileRequests.append(answer)
        saveResumeData(force: true)
    }

    private func answerTorrentFileRequests(_ data: Data?) {
        let requests = torrentFileRequests
        torrentFileRequests = []
        for request in requests { request(data) }
    }

    // MARK: Pause and resume

    func pause() {
        handle.unsetFlags([.autoManaged, .stopWhenReady])
        handle.pause()
        saveResumeData(force: true)
    }

    /// Not if the user has paused it
    func resume() {
        if store[id]?.manuallyPaused == false { doResume() }
    }

    func pauseManually() {
        guard store.update(id, { $0.manuallyPaused = true }) != nil else { return }
        pause()
    }

    func resumeManually() {
        guard store.update(id, { $0.manuallyPaused = false }) != nil else { return }
        doResume()
    }

    private func doResume() {
        session.fastReconnect.start()
        handle.unsetFlags(.stopWhenReady)
        handle.setFlags(.autoManaged)
        handle.resume()
        saveResumeData(force: true)
    }

    // MARK: Peers

    func requestTrackerAnnounce() {
        /* Trackers with a minimum announce interval are asked as soon as it allows */
        /* One by one: the engine ignores the request for all trackers at once */
        for i in handle.trackers().indices { handle.announce(toTracker: Int32(i)) }
        handle.announceToDHT()
    }

    func rememberPeers() {
        for peer in handle.peers().prefix(Self.maxKnownPeers) where peer.isOutgoing {
            /* The port of an incoming connection isn't the one to connect to */
            let known = KnownPeer(ip: peer.ip, port: Int(peer.port))
            if !knownPeers.contains(known) { knownPeers.append(known) }
        }
        /* Forget the oldest ones */
        if knownPeers.count > Self.maxKnownPeers { knownPeers.removeFirst(knownPeers.count - Self.maxKnownPeers) }
    }

    func reconnect() {
        guard handle.isValid, !handle.flags.contains(.paused) else { return }
        session.fastReconnect.start()
        for peer in knownPeers {
            /*
             * The engine gives up on a peer after 3 failed attempts, for example while Wi-Fi was off.
             * Each time a tracker names the peer, one failure is forgiven, so name it 3 times.
             */
            for _ in 0..<3 { handle.connectPeer(peer.ip, port: Int32(peer.port)) }
        }
        let status = handle.status()
        if status.hasMetadata && status.numPeers == 0 && status.connectCandidates == 0 && status.listPeers > 0 {
            /*
             * After a torrent was finished, the engine takes all known peers for useless,
             * even if there is something to download again. It only looks at them again when a new
             * one is added. So add one that leads nowhere: this Mac, on an unused port
             * (it refuses ports below 1024, and the app itself listens on 10000 or higher)
             */
            handle.connectPeer("127.0.0.1", port: 9999)
        }
        requestTrackerAnnounce()
    }

    /// Ends all connections and makes new ones
    func renewConnections() {
        let flags = handle.flags
        if flags.contains(.paused) || handle.status().state == .checkingFiles { return }
        rememberPeers()
        let managed = flags.contains(.autoManaged)
        /* Otherwise the queue could start another torrent in between */
        handle.unsetFlags(.autoManaged)
        handle.pause()
        handle.resume()
        if managed { handle.setFlags(.autoManaged) }
        reconnect()
    }

    func forceRecheck() {
        hasMissingFiles = false
        let flags = handle.flags
        let position = handle.queuePosition
        rememberPeers()
        recheckAsked = true
        handle.forceRecheck()
        /* The engine puts it to the end of the queue */
        if position >= 0 { handle.queuePosition = position }
        if flags.contains(.paused) && !flags.contains(.autoManaged) {
            /*
             * A paused torrent is never checked, it would show "Checking" forever. So let the engine
             * check it as usual and pause it again by itself as soon as it is done
             */
            handle.setFlags([.stopWhenReady, .autoManaged])
        }
    }

    // MARK: Trackers

    func addTrackers(_ trackers: [(url: String, tier: Int)], webSeeds: [String]) {
        for tracker in trackers { handle.addTracker(tracker.url, tier: Int32(tracker.tier)) }
        for seed in webSeeds { handle.addWebSeed(seed) }
        saveResumeData(force: true)
    }

    func deleteTrackers(_ urls: Set<String>) {
        handle.replaceTrackers(handle.trackers().map(\.url).filter { !urls.contains($0) })
        saveResumeData(force: true)
    }

    // MARK: Files

    var info: GRInfo? {
        if let known = cachedInfo.copy { return known }
        guard handle.isValid, let info = handle.info() else { return nil }
        cachedInfo.use { $0 = info }
        return info
    }

    var hasMetadata: Bool { info != nil }

    var filePriorities: [FilePriority] {
        if let known = cachedPriorities.copy { return known }
        let read = handle.filePriorities.map { FilePriority(engineValue: $0.intValue) }
        if !read.isEmpty { cachedPriorities.use { $0 = read } }
        return read
    }

    /// The key is the number of the file
    func setFilePriorities(_ changes: [Int: FilePriority]) {
        guard let info else { return }
        var all = filePriorities
        while all.count < info.files.count { all.append(.normal) }
        for (index, priority) in changes where all.indices.contains(index) { all[index] = priority }
        handle.filePriorities = all.map { NSNumber(value: $0.rawValue) }
        cachedPriorities.use { $0 = all }
        if hasFirstLastPiecePriority { applyFirstLastPiecePriority(true) }
        saveResumeData(force: true)
    }

    func setSequentialDownload(_ enabled: Bool) {
        if enabled { handle.setFlags(.sequential) } else { handle.unsetFlags(.sequential) }
        store.update(id) { $0.sequentialDownload = enabled }
        saveResumeData(force: true)
    }

    var isFirstLastPiecePriority: Bool { firstLast.copy }

    func setFirstLastPiecePriority(_ enabled: Bool) {
        if hasFirstLastPiecePriority == enabled { return }
        hasFirstLastPiecePriority = enabled
        firstLast.use { $0 = enabled }
        store.update(id) { $0.firstLastPiecePriority = enabled }
        guard hasMetadata else { return }
        applyFirstLastPiecePriority(enabled)
        saveResumeData(force: true)
    }

    /// Downloads the first and last pieces of every file first
    private func applyFirstLastPiecePriority(_ enabled: Bool) {
        guard let info else { return }
        let priorities = filePriorities
        /*
         * The engine takes over new file priorities a little later. Reading the pieces right after that
         * could give the old ones, so they are made from the files here
         */
        var pieces = [Int](repeating: FilePriority.ignore.rawValue, count: Int(info.numPieces))
        for (file, priority) in zip(info.files, priorities) {
            guard let range = Self.pieces(of: file, in: info) else { continue }
            for i in range where pieces.indices.contains(i) { pieces[i] = max(pieces[i], priority.rawValue) }
        }
        if enabled {
            for (file, priority) in zip(info.files, priorities) where priority != .ignore && !file.isPad {
                guard let range = Self.pieces(of: file, in: info) else { continue }
                /* The index of an AVI file at its end needs up to 1 % of the size */
                let count = Int((Double(file.size) * 0.01 / Double(info.pieceLength)).rounded(.up))
                for i in 0..<count {
                    for piece in [range.lowerBound + i, range.upperBound - i] where pieces.indices.contains(piece) {
                        pieces[piece] = FilePriority.high.rawValue
                    }
                }
            }
        }
        handle.piecePriorities = pieces.map { NSNumber(value: $0) }
    }

    private static func pieces(of file: GRFile, in info: GRInfo) -> ClosedRange<Int>? {
        guard file.size > 0, info.pieceLength > 0 else { return nil }
        let length = Int64(info.pieceLength)
        return Int(file.offset / length)...Int((file.offset + file.size - 1) / length)
    }

    func setDownloadPath(_ path: String) {
        guard store.update(id, { $0.downloadPath = path }) != nil else { return }
        isMoving = true
        session.notify(.moving(id))
        handle.moveStorage(to: path)
    }

    private func handleMoved(_ success: Bool) {
        isMoving = false
        if !success {
            /* The files are still where they were */
            let path = handle.savePath
            if !path.isEmpty { store.update(id) { $0.downloadPath = path } }
        }
        session.notify(.moved(id, success))
        saveResumeData(force: true)
        session.checkStopped()
    }

    func files() -> DownloadedFiles.Files {
        guard let info, handle.isValid else { return [:] }
        return DownloadedFiles.list(info.files.filter { !$0.isPad }.map(\.path), in: handle.savePath)
    }

    /// Only the given files are deleted. If there are none given, none
    func remove(_ files: DownloadedFiles.Files? = nil) {
        if let files { filesToDelete = (files, handle.savePath) }
        store.delete(id)
        session.remove(handle, withFiles: false)
    }

    func removeWithAllFiles() {
        store.delete(id)
        session.remove(handle, withFiles: true)
    }

    // MARK: Numbers for the details

    func advancedInfo() -> AdvancedTorrentInfo {
        let s = handle.status()
        var result = AdvancedTorrentInfo()
        result.totalSeeds = Int(s.numComplete > 0 ? s.numComplete : s.listSeeds)
        result.seeds = Int(s.numSeeds)
        result.totalLeechers = Int(s.numIncomplete > 0 ? s.numIncomplete : s.listPeers - s.listSeeds)
        result.leechers = Int(s.numPeers - s.numSeeds)
        result.downloadedPieces = Int(s.numPieces)
        result.shareRatio = Self.shareRatio(s)
        result.activeTime = s.activeSeconds
        result.seedingTime = s.seedingSeconds
        let pieces = handle.pieceAvailability().map(\.intValue)
        result.availability = Self.availability(pieces)
        if let info {
            result.filesReceivedBytes = handle.fileProgress().map(\.int64Value)
            result.filesAvailability = info.files.map { file in
                if pieces.isEmpty { return -1 }
                guard let range = Self.pieces(of: file, in: info), range.upperBound < pieces.count else { return 1 }
                return Double(range.reduce(0) { $0 + (pieces[$1] > 0 ? 1 : 0) }) / Double(range.count)
            }
        }
        return result
    }

    private static func shareRatio(_ s: GRStatus) -> Double {
        /*
         * Special case for a seeder who lost its stats,
         * also assume nobody will import a 99% done torrent
         */
        let downloaded = Double(s.allTimeDownload) < Double(s.totalDone) * 0.01 ? s.totalDone : s.allTimeDownload
        if downloaded == 0 { return s.allTimeUpload == 0 ? 0 : maxRatio }
        return min(Double(s.allTimeUpload) / Double(downloaded), maxRatio)
    }

    static func availability(_ pieces: [Int]) -> Double {
        guard let least = pieces.min() else { return 0 }
        return Double(pieces.lazy.filter { $0 > 0 && $0 > least }.count) / Double(pieces.count) + Double(least)
    }

    func trackers() -> [TrackerInfo] { handle.trackers().map(TrackerInfo.init) }

    func peers() -> [PeerInfo] { handle.peers().map(PeerInfo.init) }
}
