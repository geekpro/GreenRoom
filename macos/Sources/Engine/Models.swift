import Foundation

/// What is saved about a torrent
public struct Torrent: Codable, Equatable {
    public var id: String
    public var name: String
    public var downloadPath: String
    /// Milliseconds since 1970
    public var dateAdded: Int64
    public var error: String?
    public var manuallyPaused = false
    /// Until the metadata has arrived
    public var magnet: String?
    /// It has finished before, so that is never reported again
    public var hasFinished = false
    public var sequentialDownload = false
    public var firstLastPiecePriority = false
    /// 1 is high, 0 is normal, -1 is low
    public var priority = 0

    public var isDownloadingMetadata: Bool { magnet != nil }
}

public enum StateCode: Equatable {
    /// Not loaded (yet)
    case stopped
    case paused, queued, checking, downloading, downloadingMetadata, finished, seeding, unknown
}

public enum PeerSearch: Equatable {
    case none, searching, peersFound, noPeers, noAnswer
}

/// One line in the list
public struct TorrentInfo: Equatable {
    public static let maxEta: Int64 = 8_640_000

    public var id: String
    public var name: String
    public var dateAdded: Int64
    public var error: String?
    public var state = StateCode.stopped
    public var progress = 0
    public var receivedBytes: Int64 = 0
    public var uploadedBytes: Int64 = 0
    public var totalBytes: Int64 = 0
    public var downloadSpeed: Int64 = 0
    public var uploadSpeed: Int64 = 0
    public var eta = TorrentInfo.maxEta
    public var totalPeers = 0
    public var peers = 0
    public var sequentialDownload = false
    public var firstLastPiecePriority = false
    public var stalled = false
    public var waitingForCheck = false
    public var peerSearch = PeerSearch.none
    public var priority = 0
    public var isFinished = false

    public init(id: String, name: String, dateAdded: Int64, error: String? = nil) {
        self.id = id
        self.name = name
        self.dateAdded = dateAdded
        self.error = error
    }

    /// Changes that are shown at once and not only with the next update of the numbers
    func hasSameState(as other: TorrentInfo) -> Bool {
        id == other.id && state == other.state && stalled == other.stalled
            && waitingForCheck == other.waitingForCheck && peerSearch == other.peerSearch
            && priority == other.priority && name == other.name && error == other.error
    }
}

/// More numbers, only for the torrent whose details are open
public struct AdvancedTorrentInfo: Equatable {
    public var totalSeeds = 0
    public var seeds = 0
    public var totalLeechers = 0
    public var leechers = 0
    public var downloadedPieces = 0
    public var shareRatio = 0.0
    public var activeTime: Int64 = 0
    public var seedingTime: Int64 = 0
    public var availability = 0.0
    public var filesReceivedBytes: [Int64] = []
    public var filesAvailability: [Double] = []
    public init() {}
}

public struct TorrentFile: Equatable {
    public var index: Int
    public var path: String
    public var size: Int64
}

public struct MetaInfo: Equatable {
    public var name = ""
    public var hash = ""
    public var comment = ""
    public var createdBy = ""
    /// Seconds since 1970, 0 if unknown
    public var creationDate: Int64 = 0
    public var size: Int64 = 0
    public var pieceLength = 0
    public var pieces = 0
    /// How many entries the engine counts. Some torrents contain fillers that aren't listed in "files"
    public var fileCount = 0
    public var files: [TorrentFile] = []
    public init() {}
}

public enum FilePriority: Int, Equatable, CaseIterable {
    case ignore = 0, low = 1, normal = 4, high = 7

    /// The engine knows more steps than the four that are shown
    public init(engineValue: Int) {
        switch engineValue {
        case ...0: self = .ignore
        case 1...3: self = .low
        case 4: self = .normal
        default: self = .high
        }
    }
}

public struct TrackerInfo: Equatable {
    public enum Status { case unknown, working, updating, notContacted, notWorking }
    public var url: String
    public var message: String
    public var tier: Int
    public var status: Status
}

public struct PeerInfo: Equatable {
    public enum Connection { case bittorrent, web, utp }
    public enum Security { case unknown, notEncrypted, encrypted }
    public var ip: String
    public var port: Int
    public var client: String
    public var totalDownload: Int64
    public var totalUpload: Int64
    public var downSpeed: Int
    public var upSpeed: Int
    public var progress: Int
    public var relevance: Double
    public var connection: Connection
    public var security: Security
}

public struct SessionStats: Equatable {
    public var dhtNodes: Int64 = 0
    public var port = -1
    /// Since the app was started
    public var downloaded: Int64 = 0
    public var uploaded: Int64 = 0
    public init() {}
}

public enum AddError: Error, Equatable {
    case alreadyExists(String)
    case wrongMagnet
    case wrongFile, missingFile, wrongLink, linkFailed
    case notRunning
}

public enum MetadataError: Error { case freeSpace }

/// Everything that happens and that other parts want to know
public enum EngineEvent {
    case added(String), loaded(String), removed(String)
    case finished(String), stateChanged(String), paused(String), resumed(String)
    case moving(String), moved(String, Bool)
    case failed(String)
    case metadataLoaded(String, MetadataError?)
    case updated
    case sessionError(String), natError(String), restoreError(String)
}
