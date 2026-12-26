import AppKit
import Engine
import IOKit.pwr_mgt

/// Keeps the Mac awake while data is transferred. The display may still go to sleep
final class KeepAwake {
    /// Short breaks don't matter
    private static let rest = 60.0
    private let settings: Settings
    private var assertion: IOPMAssertionID?
    private var lastTransfer = -Double.infinity
    /// macOS slows down apps whose windows can't be seen. Not this one, whatever the setting says
    private let noNap = ProcessInfo.processInfo.beginActivity(
        options: [.userInitiatedAllowingIdleSystemSleep, .latencyCritical], reason: "Downloads continue in the background")

    init(_ settings: Settings) { self.settings = settings }

    static func isTransferring(_ t: TorrentInfo) -> Bool {
        switch t.state {
        case .downloading, .downloadingMetadata, .checking: return true
        case .seeding: return t.peers > 0 || t.uploadSpeed > 0
        default: return false
        }
    }

    func update(_ torrents: [TorrentInfo]) {
        let time = ProcessInfo.processInfo.systemUptime
        if torrents.contains(where: Self.isTransferring) { lastTransfer = time }
        set(settings.keepAwake && time - lastTransfer < Self.rest)
    }

    func stop() { set(false) }

    private func set(_ on: Bool) {
        if on, assertion == nil {
            var id = IOPMAssertionID(0)
            if IOPMAssertionCreateWithName(kIOPMAssertPreventUserIdleSystemSleep as CFString, IOPMAssertionLevel(kIOPMAssertionLevelOn),
                                           "GreenRoom is transferring" as CFString, &id) == kIOReturnSuccess { assertion = id }
        } else if !on, let id = assertion {
            IOPMAssertionRelease(id)
            assertion = nil
        }
    }
}
