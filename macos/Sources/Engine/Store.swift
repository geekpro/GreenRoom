import Foundation

/// The saved list of torrents, and what the engine needs to continue them. Every file is written
/// completely under another name first and then swapped in, so a crash never leaves half a file.
public final class Store {
    private let places: Places
    private let rows: Locked<[String: Torrent]>
    /// Everything that is written, one after the other and away from all other threads
    let writer = DispatchQueue(label: "GreenRoom.writer", qos: .utility)
    private let saveScheduled = Locked(false)
    var onChange: () -> Void = {}

    public init(places: Places) {
        self.places = places
        var read: [String: Torrent] = [:]
        if let data = try? Data(contentsOf: places.torrents) {
            do {
                for torrent in try JSONDecoder().decode([Torrent].self, from: data) { read[torrent.id] = torrent }
            } catch {
                /* Never overwrite what can't be read */
                Log.error("The list of torrents can't be read: \(error)")
                let kept = places.home.appendingPathComponent("torrents_unreadable_\(Int(Date().timeIntervalSince1970)).json")
                try? FileManager.default.moveItem(at: places.torrents, to: kept)
            }
        }
        rows = Locked(read)
    }

    /// Oldest first, which is the order in the queue of the engine
    public var all: [Torrent] {
        rows.use { Array($0.values) }.sorted { ($0.dateAdded, $0.id) < ($1.dateAdded, $1.id) }
    }

    public subscript(id: String) -> Torrent? { rows.use { $0[id] } }

    func add(_ torrent: Torrent) {
        rows.use { $0[torrent.id] = torrent }
        save()
    }

    /// Does nothing if the torrent was removed in the meantime
    @discardableResult
    func update(_ id: String, _ change: (inout Torrent) -> Void) -> Torrent? {
        let result = rows.use { all -> (Torrent?, Bool) in
            guard var torrent = all[id] else { return (nil, false) }
            let before = torrent
            change(&torrent)
            all[id] = torrent
            return (torrent, torrent != before)
        }
        if result.1 { save() }
        return result.0
    }

    func delete(_ id: String) {
        rows.use { $0[id] = nil }
        save()
        writer.async { [places] in try? FileManager.default.removeItem(at: places.resume(id)) }
    }

    private func save() {
        onChange()
        let isFirst = saveScheduled.use { scheduled -> Bool in
            defer { scheduled = true }
            return !scheduled
        }
        guard isFirst else { return }
        writer.async { [self] in
            saveScheduled.use { $0 = false }
            do {
                let encoder = JSONEncoder()
                encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
                try encoder.encode(all).write(to: places.torrents, options: .atomic)
            } catch {
                Log.error("The list of torrents was not saved: \(error)")
            }
        }
    }

    // MARK: What the engine needs to continue

    func resumeData(_ id: String) -> Data? { try? Data(contentsOf: places.resume(id)) }

    /// Only on the writer's thread
    func writeResumeData(_ id: String, _ data: Data) {
        /* It may have been deleted in the meantime */
        guard self[id] != nil else { return }
        do { try data.write(to: places.resume(id), options: .atomic) } catch {
            Log.error("Resume data of \(id) was not saved: \(error)")
        }
    }

    var engineState: Data? { try? Data(contentsOf: places.engineState) }

    func saveEngineState(_ data: Data) {
        writer.async { [places] in try? data.write(to: places.engineState, options: .atomic) }
    }

    func waitUntilSaved() { writer.sync {} }
}
