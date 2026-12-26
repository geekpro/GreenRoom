import Foundation

/// The settings of the engine, one by one as in the Android app
struct SessionSettings {
    static let connectionsLimitPerTorrent = 40
    static let uploadsLimitPerTorrent = 4
    /// How many are checked before the last one is taken
    private static let portAttempts = 50

    var downloadRateLimit = 0
    var uploadRateLimit = 0
    var port = 0
    var encryptionRequired = false

    /// Values of libtorrent
    enum Policy { static let forced = 0, enabled = 1 }
    private static let rc4Only = 2
    private static let preferTcp = 0

    /// Only once, when the engine starts
    static func startValues() -> [String: Any] {
        let v = App.version.split(separator: ".").map { Int32($0) ?? 0 }
        return [
            "dht_bootstrap_nodes": [
                "dht.libtorrent.org:25401",
                "router.bittorrent.com:6881",
                "router.utorrent.com:6881",
                "dht.transmissionbt.com:6881",
                "router.silotis.us:6881", /* For IPv6 */
            ].joined(separator: ","),
            "enable_ip_notifier": false,
            "alert_queue_size": 5000,
            "announce_to_all_trackers": true,
            "announce_to_all_tiers": true,
            /* What trackers and other peers see */
            "peer_fingerprint": EngineLibrary.fingerprint("Gr", v[0], v[1], v[2]),
            "user_agent": "\(App.name) \(App.version)",
        ]
    }

    func values(uploadAllowance: Int) -> [String: Any] {
        let policy = encryptionRequired ? Policy.forced : Policy.enabled
        return [
            "active_downloads": 4,
            "active_seeds": 100,
            "active_limit": 100,
            "max_peerlist_size": 200,
            "tick_interval": 1000,
            "inactivity_timeout": 60,
            "connections_limit": 200,
            "listen_interfaces": "0.0.0.0:\(port),[::]:\(port)",
            "max_retry_port_bind": 0,
            "enable_dht": true,
            "enable_lsd": true,
            "enable_incoming_utp": true,
            "enable_outgoing_utp": true,
            "enable_upnp": true,
            "enable_natpmp": true,
            "in_enc_policy": policy,
            "out_enc_policy": policy,
            /* The other level hides only the beginning of a connection and sends the data unencrypted */
            "allowed_enc_level": Self.rc4Only,
            "prefer_rc4": true,
            "upload_rate_limit": uploadRateLimit > 0 ? uploadRateLimit + uploadAllowance : 0,
            "download_rate_limit": downloadRateLimit,
            /*
             * By default the engine also charges estimated TCP/IP overhead to the limits. The
             * acknowledgements for a fast download then use up a low upload limit, and the engine
             * slows the download down to keep it.
             */
            "rate_limit_ip_overhead": false,
            /*
             * By default the engine limits all TCP peers together to their share of the connections, as
             * soon as uTP peers are connected too. With many slow uTP peers and a few fast TCP peers the
             * limit follows the falling speed, second by second, down to 30 kB/s, and stays there.
             */
            "mixed_mode_algorithm": Self.preferTcp,
            /* Use exactly the port that is shown to the user */
            "listen_system_port_fallback": false,
            "anonymous_mode": false,
            "seeding_outgoing_connections": true,
            /* Android can't check certificates. macOS can */
            "validate_https_trackers": true,
        ]
    }

    static func randomPort() -> Int {
        var port = 0
        for _ in 0..<portAttempts {
            port = Int.random(in: 10000...65535)
            if isPortFree(port) { break }
        }
        return port
    }

    /// For TCP and UDP
    static func isPortFree(_ port: Int) -> Bool {
        for type in [SOCK_STREAM, SOCK_DGRAM] {
            let s = socket(AF_INET6, type, 0)
            guard s >= 0 else { return false }
            defer { close(s) }
            var address = sockaddr_in6()
            address.sin6_len = UInt8(MemoryLayout<sockaddr_in6>.size)
            address.sin6_family = sa_family_t(AF_INET6)
            address.sin6_port = in_port_t(port).bigEndian
            address.sin6_addr = in6addr_any
            let result = withUnsafePointer(to: &address) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    bind(s, $0, socklen_t(MemoryLayout<sockaddr_in6>.size))
                }
            }
            if result != 0 { return false }
        }
        return true
    }
}
