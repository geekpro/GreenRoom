import Foundation
import os

/// A value that several threads use
public final class Locked<Value>: @unchecked Sendable {
    private var value: Value
    private let lock = NSLock()

    public init(_ value: Value) { self.value = value }

    public func use<T>(_ body: (inout Value) throws -> T) rethrows -> T {
        lock.lock()
        defer { lock.unlock() }
        return try body(&value)
    }

    public var copy: Value { use { $0 } }
}

/// Time that also goes on while the Mac sleeps, in seconds
public func now() -> Double {
    Double(clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW)) / 1e9
}

public enum Log {
    private static let logger = Logger(subsystem: "app.greenroom.torrent", category: "engine")
    /// For the tests, which want to see it at once
    public static var toConsole = false

    public static func info(_ text: String) {
        logger.info("\(text, privacy: .private)")
        if toConsole { print("  ·", text) }
    }

    public static func error(_ text: String) {
        logger.error("\(text, privacy: .private)")
        if toConsole { print("  !", text) }
    }
}

public enum App {
    public static let name = "GreenRoom"
    public static let version = "1.1.1"
    /// Larger files were chosen by mistake, for example a movie
    public static let maxTorrentFileSize = 16 * 1024 * 1024
}

/// Where everything is kept. The tests use a folder of their own
public struct Places {
    public let home: URL
    public init(home: URL) {
        self.home = home
        try? FileManager.default.createDirectory(at: resumeFolder, withIntermediateDirectories: true)
    }

    public static var standard: Places {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return Places(home: support.appendingPathComponent(App.name))
    }

    var torrents: URL { home.appendingPathComponent("torrents.json") }
    var settings: URL { home.appendingPathComponent("settings.json") }
    var engineState: URL { home.appendingPathComponent("engine.state") }
    var resumeFolder: URL { home.appendingPathComponent("resume") }
    func resume(_ id: String) -> URL { resumeFolder.appendingPathComponent(id + ".resume") }
}
