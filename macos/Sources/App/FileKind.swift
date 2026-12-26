import Foundation
import UniformTypeIdentifiers

enum FileKind {
    /// Not known to every Mac
    private static let others: Set<String> = ["mkv", "webm", "ogg", "ogv", "oga", "opus", "wmv", "wma", "flv", "rmvb", "rm", "vob", "divx", "ape", "mka", "ts", "m2ts"]

    static func isMedia(_ name: String) -> Bool {
        let ending = (name as NSString).pathExtension.lowercased()
        return others.contains(ending) || UTType(filenameExtension: ending)?.conforms(to: .audiovisualContent) == true
    }

    /// What isn't downloaded yet reads as zeros. No video or audio file begins with that many
    static func hasStart(_ file: URL) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: file) else { return false }
        defer { try? handle.close() }
        return (try? handle.read(upToCount: 64))?.contains { $0 != 0 } ?? false
    }
}
