import Foundation
@testable import Engine

/// Without Xcode there is no XCTest, so this is a small replacement
var failures = 0
var currentTest = ""

func check(_ ok: Bool, _ what: String) {
    print(ok ? "    ok  " : "    FAIL", what)
    if !ok { failures += 1 }
    fflush(stdout)
}

let testRoot = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("GreenRoomTests-\(getpid())")
let swarmFolder = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("swarms")

/// Keeps the main thread going, because the engine answers there
@discardableResult
func wait(_ seconds: Double, until condition: () -> Bool = { false }) -> Bool {
    let end = Date().addingTimeInterval(seconds)
    while Date() < end {
        if condition() { return true }
        RunLoop.main.run(until: Date().addingTimeInterval(0.02))
    }
    return condition()
}

func fetch(_ url: String) -> Data? { try? Data(contentsOf: URL(string: url)!) }

final class Swarm {
    private let process = Process()
    let base: String

    /// The same ports again, to come back after a stop
    let ports: (http: Int, peers: Int)

    init(_ script: String, _ arguments: [Any], ports: (http: Int, peers: Int)? = nil, environment: [String: String] = [:]) {
        /* Every test has its own, so that they can run at the same time */
        let base = 20000 + Int(getpid()) % 800 * 50
        self.ports = ports ?? (base, base + 1)
        let port = self.ports.http
        self.base = "http://127.0.0.1:\(port)"
        process.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        process.arguments = [swarmFolder.appendingPathComponent(script).path] + arguments.map { "\($0)" }
        process.environment = ProcessInfo.processInfo.environment.merging(environment) { $1 }
            .merging(["HTTP": "\(self.ports.http)", "BASE": "\(self.ports.peers)"]) { $1 }
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        try! process.run()
        wait(20) { fetch(self.base + "/stats") != nil }
    }

    func torrent(_ name: String) -> Data { fetch("\(base)/\(name).torrent")! }
    var stats: String { fetch(base + "/stats").map { String(decoding: $0, as: UTF8.self) } ?? "" }

    func stop() {
        process.terminate()
        process.waitUntilExit()
    }
}

/// The engine with a folder of its own, and without any contact to the outside
final class Client {
    let folder: URL
    let engine: TorrentEngine
    var list: [TorrentInfo] = []
    var publishes = 0
    var finished: [String] = []
    var events: [EngineEvent] = []
    var completed = 0

    init(_ name: String, minute: Double = 60, overrides: [String: Any] = [:], settings: (Settings) -> Void = { _ in }) {
        folder = testRoot.appendingPathComponent(name)
        let downloads = folder.appendingPathComponent("downloads"), torrents = folder.appendingPathComponent("torrents")
        for f in [downloads, torrents] { try! FileManager.default.createDirectory(at: f, withIntermediateDirectories: true) }
        let places = Places(home: folder.appendingPathComponent("home"))
        /* Written before the engine reads them */
        let s = Settings(file: places.settings)
        s.downloadFolder = downloads.path
        s.torrentFilesFolder = torrents.path
        s.refreshInterval = 250
        s.maxUploadSpeed = 0
        settings(s)
        var values: [String: Any] = [
            "allow_multiple_connections_per_ip": true, "enable_dht": false, "enable_lsd": false,
            "enable_upnp": false, "enable_natpmp": false,
            "listen_interfaces": "127.0.0.1:\(SessionSettings.randomPort())",
        ]
        values.merge(overrides) { $1 }
        engine = TorrentEngine(places: places, overrides: values, limitLocalPeers: true, minute: minute)
        engine.onList = { [unowned self] in list = $0; publishes += 1 }
        engine.onFinished = { [unowned self] in finished.append($0.id) }
        engine.onEvent = { [unowned self] in events.append($0) }
        engine.onAllCompleted = { [unowned self] in completed += 1 }
        engine.start()
    }

    var downloads: URL { folder.appendingPathComponent("downloads") }
    subscript(id: String) -> TorrentInfo? { list.first { $0.id == id } }

    @discardableResult
    func add(_ data: Data) -> Result<String, AddError> {
        var result: Result<String, AddError>?
        engine.addTorrentFile(data) { result = $0 }
        wait(10) { result != nil }
        return result!
    }

    func magnet(_ uri: String) -> Result<String, AddError> {
        var result: Result<String, AddError>?
        engine.addMagnet(uri) { result = $0 }
        wait(10) { result != nil }
        return result!
    }

    @discardableResult
    func stop() -> Double {
        let start = now()
        let done = Locked(false)
        engine.stop { done.use { $0 = true } }
        wait(40) { done.copy }
        return now() - start
    }

    func exists(_ path: String) -> Bool { FileManager.default.fileExists(atPath: downloads.appendingPathComponent(path).path) }
}

/// Reading waits for the engine, which must not happen on the main thread
func background<T>(_ action: @escaping () -> T) -> T {
    let result = Locked<T?>(nil)
    DispatchQueue.global().async { let value = action(); result.use { $0 = value } }
    wait(20) { result.copy != nil }
    return result.copy!
}

func makeFile(_ url: URL, megabytes: Int) {
    try! FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    var data = Data(capacity: megabytes << 20)
    var x: UInt64 = 88172645463325252
    for _ in 0..<(megabytes << 17) {
        x ^= x << 13; x ^= x >> 7; x ^= x << 17
        withUnsafeBytes(of: x) { data.append(contentsOf: $0) }
    }
    try! data.write(to: url)
}
