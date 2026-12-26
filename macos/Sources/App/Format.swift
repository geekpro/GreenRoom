import Engine
import Foundation

/// Numbers in words, exactly as Android writes them
enum Format {
    /// Decimal units like Finder
    static func size(_ bytes: Int64, short: Bool = false) -> String {
        var value = Double(max(0, bytes))
        var unit = "B"
        for next in ["kB", "MB", "GB", "TB", "PB"] where value > 900 {
            value /= 1000
            unit = next
        }
        let digits: Int
        if unit == "B" || value >= 100 { digits = 0 }
        else if value < 1 { digits = 2 }
        else if value < 10 { digits = short ? 1 : 2 }
        else { digits = short ? 0 : 2 }
        return String(format: "%.\(digits)f %@", value, unit)
    }

    private static func kilobytes(_ bytes: Int64) -> String { "\(Int64((Double(bytes) / 1000).rounded())) kB/s" }

    static func download(_ bytes: Int64) -> String {
        let megabytes = Double(bytes) / 1e6
        if megabytes < 1 { return kilobytes(bytes) }
        return String(format: megabytes < 10 ? "%.2f MB/s" : "%.1f MB/s", megabytes)
    }

    static func totalSpeeds(_ download: Int64, _ upload: Int64, stacked: Bool = false) -> String {
        "↓ \(self.download(download))\(stacked ? "\n" : " | ")↑ \(kilobytes(upload))"
    }

    static func tileSpeeds(_ download: Int64, _ upload: Int64) -> String {
        "↓ \(size(download, short: true))/s   ↑ \(size(upload, short: true))/s"
    }

    static func count(_ n: Int, _ one: String, _ many: String) -> String { "\(n) \(n == 1 ? one : many)" }

    static func duration(_ seconds: Int64) -> String {
        let d = seconds / 86400, h = seconds / 3600 % 24, m = seconds / 60 % 60, s = seconds % 60
        if d > 0 { return "\(d) d. \(h) h. \(m) m" }
        if h > 0 { return "\(h) h. \(m) m. \(s) s" }
        return m > 0 ? "\(m) m. \(s) s" : "\(s) s"
    }

    static func eta(_ seconds: Int64) -> String { seconds <= 0 || seconds >= TorrentInfo.maxEta ? "∞" : duration(seconds) }

    private static let dateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.dateStyle = .medium
        f.timeStyle = .medium
        return f
    }()

    static func date(_ secondsSince1970: Double) -> String { dateFormatter.string(from: Date(timeIntervalSince1970: secondsSince1970)) }
}

/// The texts of a tile
struct TileTexts: Equatable {
    var state: String, note: String, numbers: String, speeds: String, error: String

    init(_ t: TorrentInfo) {
        state = Self.state(t)
        note = Self.note(t)
        numbers = Self.numbers(t)
        speeds = Format.tileSpeeds(t.downloadSpeed, t.uploadSpeed)
        error = t.error.map { "Error: \($0)" } ?? ""
    }

    private static func state(_ t: TorrentInfo) -> String {
        let word: String
        switch t.state {
        case .downloading: word = t.stalled ? "Stalled" : "Downloading"
        case .seeding: word = "Seeding"
        case .paused, .finished: word = "Paused"
        case .checking: word = "Checking"
        case .downloadingMetadata: word = "Getting metadata"
        case .queued: word = "Queued"
        case .stopped: word = t.error == nil ? "Loading" : "Stopped"
        case .unknown: word = "Loading"
        }
        return t.totalBytes <= 0 ? word : "\(word), \(t.progress)%"
    }

    /// What a check waits for, or what the search for peers has found
    private static func note(_ t: TorrentInfo) -> String {
        if t.waitingForCheck { return "waiting for its turn" }
        switch t.peerSearch {
        case .none: return ""
        case .searching: return "looking for peers"
        case .noPeers: return "no peers found"
        case .noAnswer: return "no tracker answered"
        case .peersFound:
            /* Found are those a tracker named. Many of them can't be reached or have left */
            return Format.count(max(t.totalPeers, t.peers), "peer", "peers") + " found, "
                + (t.peers > 0 ? "\(t.peers) connected" : "none connected")
        }
    }

    /// How much of how much, how long it still takes, and the connected peers
    private static func numbers(_ t: TorrentInfo) -> String {
        let amount = amount(t)
        let isActive = t.state == .downloading || t.state == .downloadingMetadata || t.state == .seeding
        /* The result of a search says it already */
        if !isActive || t.peerSearch == .peersFound { return amount }
        /* Not torn apart at the end of a line */
        let peers = Format.count(t.peers, "peer", "peers").replacingOccurrences(of: " ", with: "\u{A0}")
        return amount.isEmpty ? peers : "\(amount), \(peers)"
    }

    private static func amount(_ t: TorrentInfo) -> String {
        if t.totalBytes <= 0 { return "" }
        let numbers = "\(Format.size(t.isCompleted ? t.totalBytes : t.receivedBytes)) of \(Format.size(t.totalBytes))"
        guard t.state == .downloading, !t.stalled, t.eta > 0, t.eta < TorrentInfo.maxEta else { return numbers }
        let h = t.eta / 3600, m = t.eta / 60 % 60, s = t.eta % 60
        return numbers + ", " + (h > 0 ? "\(h)h \(m)m \(s)s" : m > 0 ? "\(m)m \(s)s" : "\(s)s") + " left"
    }
}

extension TorrentInfo {
    var isCompleted: Bool { isFinished }
    var isPaused: Bool { state == .paused || state == .finished }
}
