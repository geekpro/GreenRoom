import Foundation

/// The settings, with the defaults of the Android app. A change is saved and reported at once
public final class Settings {
    public enum Key: String, CaseIterable {
        case uiMode, tileSize, refreshInterval, showTotalSpeeds
        case maxDownloadSpeed, maxUploadSpeed
        case useRandomPort, fixedPort, requireEncryption, stallRecovery
        case downloadFolder, torrentFilesFolder
        case finishedSound, removeWhenSeeding, shutdownWhenComplete
        case keepAwake
        /* Not on the settings page */
        case detailsShown, askedForLinks, askedForNotifications
    }

    public enum UIMode: String { case auto, light, dark }
    public enum TileSize: String { case full = "normal", half, compact }
    public static let refreshIntervals = [1000, 2000, 3000, 5000, 10000]

    private let file: URL
    private let values: Locked<[String: Any]>
    private let observers = Locked<[(Key) -> Void]>([])

    public init(file: URL) {
        self.file = file
        var read: [String: Any] = [:]
        if let data = try? Data(contentsOf: file),
           let saved = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            read = saved
        }
        values = Locked(read)
    }

    /// Called on the thread that made the change
    public func observe(_ observer: @escaping (Key) -> Void) { observers.use { $0.append(observer) } }

    private func get<T>(_ key: Key, _ standard: T) -> T { values.use { $0[key.rawValue] as? T } ?? standard }

    private func set(_ key: Key, _ value: Any) {
        let changed = values.use { all -> Bool in
            if let old = all[key.rawValue] as? NSObject, old == value as? NSObject { return false }
            all[key.rawValue] = value
            if let data = try? JSONSerialization.data(withJSONObject: all, options: [.prettyPrinted, .sortedKeys]) {
                do { try data.write(to: file, options: .atomic) } catch { Log.error("Settings not saved: \(error)") }
            }
            return true
        }
        if changed { for observer in observers.copy { observer(key) } }
    }

    private static var downloads: String {
        FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask)[0].path
    }

    public var uiMode: UIMode {
        get { UIMode(rawValue: get(.uiMode, "")) ?? .dark } set { set(.uiMode, newValue.rawValue) } }
    public var tileSize: TileSize {
        get { TileSize(rawValue: get(.tileSize, "")) ?? .full } set { set(.tileSize, newValue.rawValue) } }
    /// Milliseconds
    public var refreshInterval: Int {
        get { max(250, get(.refreshInterval, 2000)) } set { set(.refreshInterval, newValue) } }
    public var showTotalSpeeds: Bool { get { get(.showTotalSpeeds, true) } set { set(.showTotalSpeeds, newValue) } }
    /// Bytes per second, 0 is unlimited. Speeds are shown in decimal units, so the limits use them too
    public var maxDownloadSpeed: Int { get { get(.maxDownloadSpeed, 0) } set { set(.maxDownloadSpeed, newValue) } }
    public var maxUploadSpeed: Int { get { get(.maxUploadSpeed, 25_000) } set { set(.maxUploadSpeed, newValue) } }
    public var useRandomPort: Bool { get { get(.useRandomPort, true) } set { set(.useRandomPort, newValue) } }
    /// 0 if none has been kept yet
    public var fixedPort: Int { get { get(.fixedPort, 0) } set { set(.fixedPort, newValue) } }
    public var requireEncryption: Bool { get { get(.requireEncryption, false) } set { set(.requireEncryption, newValue) } }
    public var stallRecovery: Bool { get { get(.stallRecovery, true) } set { set(.stallRecovery, newValue) } }
    public var downloadFolder: String { get { get(.downloadFolder, Self.downloads) } set { set(.downloadFolder, newValue) } }
    public var torrentFilesFolder: String {
        get { get(.torrentFilesFolder, Self.downloads) } set { set(.torrentFilesFolder, newValue) } }
    public var finishedSound: Bool { get { get(.finishedSound, true) } set { set(.finishedSound, newValue) } }
    public var removeWhenSeeding: Bool { get { get(.removeWhenSeeding, false) } set { set(.removeWhenSeeding, newValue) } }
    public var shutdownWhenComplete: Bool {
        get { get(.shutdownWhenComplete, false) } set { set(.shutdownWhenComplete, newValue) } }
    public var keepAwake: Bool { get { get(.keepAwake, true) } set { set(.keepAwake, newValue) } }
    public var detailsShown: Bool { get { get(.detailsShown, false) } set { set(.detailsShown, newValue) } }
    public var askedForLinks: Bool { get { get(.askedForLinks, false) } set { set(.askedForLinks, newValue) } }
    public var askedForNotifications: Bool {
        get { get(.askedForNotifications, false) } set { set(.askedForNotifications, newValue) } }
}
