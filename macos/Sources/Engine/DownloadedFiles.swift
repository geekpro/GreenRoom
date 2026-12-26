import Foundation

/// The places of a torrent's files on the disk.
///
/// The Mac's file system usually ignores the case of letters, so the same file can be written in different ways.
/// The key is the path in lower case, the value is the real file.
enum DownloadedFiles {
    typealias Files = [String: String]

    static func list(_ paths: [String], in folder: String) -> Files {
        list(paths.map { (folder as NSString).appendingPathComponent($0) })
    }

    static func list(_ paths: [String]) -> Files {
        Dictionary(paths.map { ($0.precomposedStringWithCanonicalMapping.lowercased(), $0) }) { first, _ in first }
    }

    /// Also deletes folders of the torrent that became empty, but never the download folder itself
    static func delete(_ files: Files, folder: String?) {
        let manager = FileManager.default
        for file in files.values where manager.fileExists(atPath: file) {
            do { try manager.removeItem(atPath: file) } catch { Log.error("Unable to delete a file: \(error)") }
        }
        guard let folder, !folder.isEmpty else { return }
        for file in files.values {
            var directory = (file as NSString).deletingLastPathComponent
            while directory.hasPrefix(folder + "/") {
                /* Finder leaves this file behind in folders that somebody looked at */
                if (try? manager.contentsOfDirectory(atPath: directory)) == [".DS_Store"] {
                    try? manager.removeItem(atPath: directory + "/.DS_Store")
                }
                /* Only deletes empty folders */
                if rmdir(directory) != 0 { break }
                directory = (directory as NSString).deletingLastPathComponent
            }
        }
    }
}
