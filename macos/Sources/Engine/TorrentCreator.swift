import Bridge
import Foundation

/// Makes a .torrent file from a file or a folder
public struct TorrentCreator {
    public enum Version: Int, CaseIterable { case hybrid, v1Only, v2Only }
    public enum Failure: Error, Equatable {
        case wrongTracker(String), wrongWebSeed(String), empty, notReadable(String), notSaved(String)
    }
    /// KiB, 0 is automatic
    public static let pieceSizes = [0, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768]

    public var source: URL
    public var target: URL
    public var pieceSize = 0
    public var version = Version.hybrid
    public var isPrivate = false
    public var comment = ""
    /// One per line
    public var trackers = ""
    public var webSeeds = ""
    /// Ends of file names, separated by |
    public var skipFiles = ""

    public init(source: URL, target: URL) {
        self.source = source
        self.target = target
    }

    private static func lines(_ text: String) -> [String] {
        text.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    /// Reads all files, so it can take minutes. Progress is in percent, both on any thread
    public func build(progress: @escaping (Int) -> Void) throws {
        let trackers = try Self.lines(trackers).map { line -> String in
            guard let url = Link.trackerAddress(line) else { throw Failure.wrongTracker(line) }
            return url
        }
        let webSeeds = try Self.lines(webSeeds).map { line -> String in
            guard let url = Link.trackerAddress(line) else { throw Failure.wrongWebSeed(line) }
            return url
        }
        let skipped = skipFiles.split(separator: "|")
            .map { $0.trimmingCharacters(in: .whitespaces).lowercased() }.filter { !$0.isEmpty }

        let builder = GRTorrentBuilder()
        builder.path = source.path
        builder.pieceSize = Int32(pieceSize * 1024)
        builder.version = version == .hybrid ? .hybrid : version == .v1Only ? .V1 : .V2
        builder.isPrivate = isPrivate
        builder.comment = comment
        builder.creator = "\(App.name) \(App.version)"
        builder.trackers = trackers
        builder.webSeeds = webSeeds
        builder.accept = { path in
            let name = (path as NSString).lastPathComponent.lowercased()
            /* Finder's own file */
            return name != ".ds_store" && !skipped.contains { name.hasSuffix($0) }
        }
        builder.progress = { piece, count in progress(count > 0 ? Int(Int64(piece) * 100 / Int64(count)) : 0) }
        let data: Data
        do { data = try builder.build() } catch { throw Failure.notReadable(error.localizedDescription) }
        do { try data.write(to: target, options: .atomic) } catch { throw Failure.notSaved(error.localizedDescription) }
    }
}
