// swift-tools-version: 6.0
// Built by build.sh. The libraries come from deps.sh.
import PackageDescription

let root = Context.packageDirectory
let deps = root + "/deps"

// Must be the same as when libtorrent was built (deps/build-libtorrent/CMakeFiles/torrent-rasterbar.dir/flags.make)
let libtorrentDefines = [
    "BOOST_ASIO_HAS_STD_CHRONO", "BOOST_ASIO_NO_DEPRECATED", "BOOST_EXCEPTION_DISABLE", "BOOST_JSON_HEADER_ONLY",
    "BOOST_SYSTEM_USE_UTF8", "OPENSSL_NO_DTLS1", "OPENSSL_NO_SSL2", "OPENSSL_NO_SSL3", "OPENSSL_NO_TLS1",
    "OPENSSL_NO_TLS1_1", "TORRENT_ABI_VERSION=2", "TORRENT_SSL_PEERS", "TORRENT_USE_LIBCRYPTO", "TORRENT_USE_OPENSSL",
].flatMap { ["-D" + $0] }

let package = Package(
    name: "GreenRoom",
    platforms: [.macOS("27.0")],
    targets: [
        .target(
            name: "Bridge",
            path: "Sources/Bridge",
            cxxSettings: [
                .unsafeFlags(["-fobjc-arc", "-isystem", deps + "/install/include", "-isystem", deps + "/boost-1.90.0"]
                    + libtorrentDefines),
            ],
            linkerSettings: [
                .unsafeFlags(["-L" + deps + "/install/lib"]),
                .linkedLibrary("torrent-rasterbar"),
                .linkedLibrary("datachannel-static"),
                .linkedLibrary("juice-static"),
                .linkedLibrary("usrsctp"),
                .linkedLibrary("ssl"),
                .linkedLibrary("crypto"),
                .linkedLibrary("c++"),
                .linkedFramework("CoreFoundation"),
                .linkedFramework("SystemConfiguration"),
                .linkedFramework("Security"),
            ]
        ),
        .target(name: "Engine", dependencies: ["Bridge"], path: "Sources/Engine",
                swiftSettings: [.swiftLanguageMode(.v5)]),
        .executableTarget(name: "GreenRoom", dependencies: ["Engine"], path: "Sources/App",
                          swiftSettings: [.swiftLanguageMode(.v5)]),
        .executableTarget(name: "EngineTests", dependencies: ["Engine", "Bridge"], path: "Tests",
                          swiftSettings: [.swiftLanguageMode(.v5)]),
    ],
    cxxLanguageStandard: .cxx20
)
