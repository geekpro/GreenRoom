import Bridge
import Foundation

public enum EngineLibrary {
    public static var version: String { GRSession.libraryVersion() }

    static func fingerprint(_ letters: String, _ major: Int32, _ minor: Int32, _ tiny: Int32) -> String {
        GRSession.fingerprint(letters, major: major, minor: minor, tiny: tiny)
    }
}

extension MetaInfo {
    init(_ info: GRInfo) {
        self.init()
        name = info.name
        hash = info.hashString
        comment = info.comment
        createdBy = info.creator
        creationDate = info.creationDate
        size = info.totalSize
        pieceLength = Int(info.pieceLength)
        pieces = Int(info.numPieces)
        fileCount = info.files.count
        files = info.files.enumerated().filter { !$1.isPad }.map { TorrentFile(index: $0, path: $1.path, size: $1.size) }
    }
}

extension TrackerInfo {
    init(_ t: GRTracker) {
        url = t.url
        tier = Int(t.tier)
        let answer = t.announces.first { !$0.message.isEmpty }?.message ?? ""
        let error = t.announces.first { !$0.lastError.isEmpty }?.lastError ?? ""
        let failed = t.announces.contains { !$0.updating && $0.fails > 0 }
        let ok = t.announces.contains { !$0.updating && $0.fails == 0 }
        /* The order matters. Each tracker is asked for up to two hashes, and an unused one never fails */
        if t.announces.isEmpty {
            status = .unknown
            message = ""
        } else if t.announces.contains(where: \.updating) {
            status = .updating
            message = ""
        } else if ok && t.verified {
            status = .working
            message = answer
        } else {
            status = failed ? .notWorking : .notContacted
            message = answer.isEmpty ? error : answer
        }
    }
}

extension PeerInfo {
    init(_ p: GRPeer) {
        ip = p.ip
        port = Int(p.port)
        client = p.client
        totalDownload = p.totalDownload
        totalUpload = p.totalUpload
        downSpeed = Int(p.downSpeed)
        upSpeed = Int(p.upSpeed)
        progress = Int(p.progressPpm) / 10000
        relevance = p.relevance
        connection = p.isUtp ? .utp : p.isWebSeed ? .web : .bittorrent
        security = !p.isConnected ? .unknown : p.isEncrypted ? .encrypted : .notEncrypted
    }
}
