import AppKit
import Engine

/* For tests: GreenRoom --data-dir FOLDER keeps everything there and leaves the real list alone. It talks only
   to peers on this Mac, so no test can reach the internet by accident */
let arguments = CommandLine.arguments
let testFolder = arguments.firstIndex(of: "--data-dir").flatMap { arguments.indices.contains($0 + 1) ? arguments[$0 + 1] : nil }
Log.toConsole = testFolder != nil

let testValues: [String: Any] = [
    "allow_multiple_connections_per_ip": true, "enable_dht": false, "enable_lsd": false, "enable_upnp": false, "enable_natpmp": false,
    "listen_interfaces": "127.0.0.1:\(Int.random(in: 10000...65535))",
]

let app = NSApplication.shared
let engine = TorrentEngine(places: testFolder.map { Places(home: URL(fileURLWithPath: $0)) } ?? .standard,
                           overrides: testFolder == nil ? [:] : testValues,
                           limitLocalPeers: testFolder != nil)
let delegate = AppDelegate(engine, isTest: testFolder != nil)
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
