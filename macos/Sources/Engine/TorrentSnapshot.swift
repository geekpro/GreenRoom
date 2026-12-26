import Bridge
import Foundation

/// Copy of the live values shown for one torrent.
///
/// The engine pushes these for all changed torrents at once, so the interface never has to ask the
/// engine (and wait for its network thread) torrent by torrent.
struct TorrentSnapshot: Equatable {
    var state: StateCode
    var progress: Int
    var receivedBytes: Int64
    /// Everything that came in since the start of the app, never gets smaller
    var arrivedBytes: Int64
    var sentBytes: Int64
    var totalWanted: Int64
    var downloadSpeed: Int64
    var uploadSpeed: Int64
    var eta: Int64
    var totalPeers: Int
    var connectedPeers: Int
    var sequentialDownload: Bool
    var finished: Bool
    /// By the user, not by the queue
    var paused: Bool
    var hasMetadata: Bool
    /// Its turn to be checked hasn't come yet
    var waitingForCheck: Bool

    init(_ s: GRStatus) {
        let isPaused = s.flags.contains(.paused)
        let autoManaged = s.flags.contains(.autoManaged)
        finished = s.isFinished
        state = Self.stateCode(s.state, paused: isPaused, autoManaged: autoManaged, finished: finished)
        paused = isPaused && !autoManaged
        hasMetadata = s.hasMetadata
        sequentialDownload = s.flags.contains(.sequential)
        totalWanted = s.totalWanted
        arrivedBytes = s.totalPayloadDownload
        sentBytes = s.allTimeUpload
        connectedPeers = Int(s.numPeers)
        let swarm = Int(s.numComplete) + Int(s.numIncomplete)
        totalPeers = swarm > 0 ? swarm : Int(s.listPeers)

        /* While checking, the engine still reports the speed from before */
        downloadSpeed = state != .downloading ? 0 : Int64(s.downloadRate)
        uploadSpeed = isPaused || state == .checking ? 0 : Int64(s.uploadRate)
        receivedBytes = s.totalDone
        progress = max(0, min(100, Int(s.progressPpm) / 10000))
        waitingForCheck = false
        if state == .checking {
            /* How much is checked, not how much is downloaded */
            waitingForCheck = isPaused
            receivedBytes = waitingForCheck ? 0 : Int64(Double(totalWanted) * Double(s.progressPpm) / 1e6)
            progress = waitingForCheck ? 0 : progress
        }
        let left = totalWanted - s.totalWantedDone
        if state != .downloading || (left > 0 && downloadSpeed <= 0) {
            eta = TorrentInfo.maxEta
        } else {
            eta = left <= 0 ? 0 : min(left / downloadSpeed, TorrentInfo.maxEta)
        }
    }

    /// How it looks as soon as the engine has done what the button was pressed for
    func withPaused(_ paused: Bool) -> TorrentSnapshot {
        if paused == self.paused { return self }
        var copy = self
        if paused {
            copy.state = finished ? .finished : .paused
        } else if !hasMetadata {
            copy.state = .downloadingMetadata
        } else {
            copy.state = finished ? .seeding : .downloading
        }
        copy.downloadSpeed = 0
        copy.uploadSpeed = 0
        copy.eta = TorrentInfo.maxEta
        copy.paused = paused
        copy.waitingForCheck = false
        return copy
    }

    private static func stateCode(_ state: GRState, paused: Bool, autoManaged: Bool, finished: Bool) -> StateCode {
        let checking = state == .checkingFiles || state == .checkingResumeData
        if paused {
            /* The engine checks one torrent after another */
            if checking && autoManaged { return .checking }
            if finished { return .finished }
            /* Paused by the queue, not by the user: it starts by itself when a slot is free */
            return autoManaged ? .queued : .paused
        }
        if checking { return .checking }
        if state == .downloadingMetadata { return .downloadingMetadata }
        if finished { return .seeding }
        return state == .downloading ? .downloading : .unknown
    }
}
