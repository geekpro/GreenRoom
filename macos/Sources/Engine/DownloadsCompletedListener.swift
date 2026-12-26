import Foundation

/// Calls back when a download has finished and nothing else is left to download.
///
/// Paused torrents don't count. Stalled, queued, checking and all other unfinished ones do. Pausing
/// or removing the last torrent, or opening the app with nothing to do, never counts as finishing.
final class DownloadsCompletedListener {
    /// The engine reports the last changes, e.g. of the other torrents, within this time
    private static let settleTime = 3.0 /* s */

    private let session: TorrentSession
    private let completed: () -> Void
    /*
     * The engine also reports complete torrents as finished when they are loaded
     * at the start or were checked. A download has only finished if data
     * has arrived since the last time.
     */
    private var arrivedBefore: [String: Int64] = [:]
    private var hasFinished = false
    private var check: DispatchWorkItem?

    init(session: TorrentSession, completed: @escaping () -> Void) {
        self.session = session
        self.completed = completed
    }

    /// On the thread of the rules
    func torrentFinished(_ id: String) {
        let arrived = session.task(id)?.handle.status().totalPayloadDownload ?? 0
        if arrived > arrivedBefore[id] ?? 0 { hasFinished = true }
        arrivedBefore[id] = arrived
        /* The last one can also turn out to be complete after a recheck */
        guard hasFinished else { return }
        check?.cancel()
        let item = DispatchWorkItem { [weak self] in if let self, self.isNothingLeft { self.completed() } }
        check = item
        session.queue.asyncAfter(deadline: .now() + Self.settleTime, execute: item)
    }

    private var isNothingLeft: Bool {
        session.store.all.allSatisfy { torrent in
            guard let snapshot = session.snapshot(torrent.id) else {
                /* Can't be loaded because of an error, so it would never finish */
                return torrent.error != nil || torrent.manuallyPaused
            }
            return snapshot.finished || snapshot.paused
        }
    }
}
