import Foundation

/// When and how the engine calls peers.
///
/// By itself it calls every peer without encryption first, also those that support it. So most of
/// the time only encrypted connections are made, and once a minute there is a short time in which
/// the peers that refused are called without encryption. If encryption is required, that never
/// happens.
///
/// The engine also calls a peer again only 60 seconds after the last connection to it. So after pause
/// and resume, or after all connections were renewed, a torrent would wait for a minute
/// although its peers are known. This shortens the wait for a moment.
///
/// The waiting times get longer with every failed attempt, and after 3 of them the engine gives up on a
/// peer. A refused encryption isn't counted as a failure, but a peer that can't be reached is, so
/// the shortest wait is used only right after a start.
///
/// Everything here runs on the thread of the rules.
final class FastReconnect {
    /* Seconds */
    private static let normalWait = 60, refusedWait = 15, startWait = 4, shortWait = 2
    private static let startDuration = 15.0, shortDuration = 20.0, encryptedDuration = 50.0, allDuration = 10.0

    private let queue: DispatchQueue
    private let isEncryptionRequired: () -> Bool
    private let apply: ([String: Any]) -> Void
    private var next: DispatchWorkItem?
    private var starting = false
    private var stopped = false

    init(queue: DispatchQueue, isEncryptionRequired: @escaping () -> Bool, apply: @escaping ([String: Any]) -> Void) {
        self.queue = queue
        self.isEncryptionRequired = isEncryptionRequired
        self.apply = apply
    }

    /// After something was started or resumed, or has stalled
    func start() {
        if starting || stopped { return }
        if isEncryptionRequired() {
            allowAll()
            return
        }
        starting = true
        set(wait: Self.startWait, encryptedOnly: true)
        schedule(Self.startDuration) { $0.allowAll() }
    }

    /// Calls all known peers now, in every way the settings allow
    func allowAll() {
        starting = false
        set(wait: Self.shortWait, encryptedOnly: false)
        /* The shorter, the fewer peers are called without encryption that would support it */
        schedule(isEncryptionRequired() ? Self.shortDuration : Self.allDuration) { $0.encryptedOnly() }
    }

    func stop() {
        stopped = true
        next?.cancel()
    }

    private func encryptedOnly() {
        set(wait: Self.normalWait, encryptedOnly: true)
        schedule(Self.encryptedDuration) { $0.allowRefused() }
    }

    private func allowRefused() {
        set(wait: isEncryptionRequired() ? Self.normalWait : Self.refusedWait, encryptedOnly: false)
        schedule(Self.allDuration) { $0.encryptedOnly() }
    }

    private func schedule(_ seconds: Double, _ step: @escaping (FastReconnect) -> Void) {
        next?.cancel()
        guard !stopped else { return }
        let item = DispatchWorkItem { [weak self] in if let self, !self.stopped { step(self) } }
        next = item
        queue.asyncAfter(deadline: .now() + seconds, execute: item)
    }

    private func set(wait: Int, encryptedOnly: Bool) {
        guard !stopped else { return }
        let forced = encryptedOnly || isEncryptionRequired()
        apply(["min_reconnect_time": wait,
               "out_enc_policy": forced ? SessionSettings.Policy.forced : SessionSettings.Policy.enabled])
    }
}
