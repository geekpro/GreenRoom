import Bridge
import Foundation
@testable import Engine

setvbuf(stdout, nil, _IOLBF, 0)
signal(SIGPIPE, SIG_IGN)

let tests: [(String, () -> Void)] = [
    ("rules", testRules),
    ("download", testDownload),
    ("files", testFiles),
    ("remove", testRemove),
    ("queue", testQueue),
    ("magnet", testMagnetAndCreate),
    ("encryption", testEncryption),
    ("stall", testStall),
    ("complete", testComplete),
    ("recheck", testRecheck),
    ("overhead", testUploadLimit),
    ("mixed", testMixedSwarm),
]
var wanted = Array(CommandLine.arguments.dropFirst())
if wanted == ["--list"] { for test in tests { print(test.0) }; exit(0) }
if wanted.first == "-v" { Log.toConsole = true; wanted.removeFirst() }
for (name, test) in tests where wanted.isEmpty || wanted.contains(name) {
    print("==", name)
    currentTest = name
    test()
}
try? FileManager.default.removeItem(at: testRoot)
print(failures == 0 ? "ALL PASSED" : "\(failures) FAILED")
exit(failures == 0 ? 0 : 1)

// MARK: - Without the network

func testRules() {
    let hash = String(repeating: "a1", count: 20)
    check(Link(" \(hash)\n") == .magnet("magnet:?xt=urn:btih:\(hash)"), "a bare hash is a magnet link")
    check(Link("MAGNET:?xt=urn:btih:\(hash)") == .magnet("MAGNET:?xt=urn:btih:\(hash)"), "capital letters")
    check(Link("example.org/a.torrent") == .web("http://example.org/a.torrent"), "a link without http")
    check(Link("") == nil && Link("ftp://example.org/a") == nil && Link("hello world") == nil, "wrong links")
    check(Link.trackerAddress("udp://tracker.example.org:1337/announce") != nil, "a tracker")
    check(Link.trackerAddress("ftp://x.org") == nil && Link.trackerAddress("not a tracker") == nil, "wrong trackers")
    for (address, ok) in [("8.8.8.8", true), ("10.1.2.3", false), ("172.20.0.1", false), ("192.168.1.1", false),
                          ("100.64.0.1", false), ("127.0.0.1", false), ("0.0.0.0", false), ("169.254.1.1", false),
                          ("[::1]", false), ("[fe80::1]", false), ("[fd00::1]", false), ("[::ffff:192.168.0.1]", false),
                          ("[2606:4700::1111]", true), ("224.0.0.1", false), ("localhost", false)] {
        check(LinkFetcher.isAllowed(URL(string: "http://\(address)/x")!) == ok, "\(address) \(ok ? "allowed" : "refused")")
    }
    check(abs(TorrentDownload.availability([2, 1, 1, 0]) - 0.75) < 1e-9, "availability 0.75")
    check(abs(TorrentDownload.availability([2, 1, 1, 1]) - 1.25) < 1e-9, "availability 1.25")
    check(TorrentEngine.fileName("../a/b:c") == "_a_b_c", "a name with slashes: \(TorrentEngine.fileName("../a/b:c"))")
    check(TorrentEngine.fileName("...") == "torrent" && TorrentEngine.fileName(String(repeating: "ü", count: 300)).utf8.count <= 220, "odd names")
    var overhead = UploadOverhead()
    check(!overhead.update(sent: 0, payload: 0, time: 0) && overhead.allowance == 12000, "allowance at the start")
    check(overhead.update(sent: 40000, payload: 10000, time: 1) && overhead.allowance == 42000, "allowance grows at once")
    _ = overhead.update(sent: 40000, payload: 10000, time: 2)
    check(overhead.update(sent: 40000, payload: 10000, time: 3) && overhead.allowance == 35160, "and falls slowly")
    let root = testRoot.appendingPathComponent("links")
    try! FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    check(SessionSettings.isPortFree(SessionSettings.randomPort()), "a free port")
}

// MARK: - Downloading

func testDownload() {
    let swarm = Swarm("swarm.py", [2, 6, 40, 8000, "take"])
    defer { swarm.stop() }
    var client = Client("download")
    guard case .success(let name) = client.add(swarm.torrent("t1")) else { return check(false, "added") }
    check(name == "debian-like-netinst-test-1.iso", "added at once: \(name)")
    check(wait(5) { client.list.count == 1 }, "in the list")
    let id = client.list[0].id
    /* These peers don't know encryption, and the first 15 seconds are only for those who do */
    check(wait(25) { client[id]!.state == .downloading && client[id]!.downloadSpeed > 1_000_000 }, "downloading: \(client[id]!.downloadSpeed / 1000) kB/s")
    check(client.add(swarm.torrent("t1")) == .failure(.alreadyExists(name)), "adding again is reported")
    check(client.add(Data("hello".utf8)) == .failure(.wrongFile), "a wrong file is reported")
    let trackers = background { client.engine.trackers(id)! }
    check(trackers.count == 1 && trackers[0].status == .working, "tracker works")
    check(client[id]!.peers > 2, "\(client[id]!.peers) peers, \(client[id]!.totalPeers) in the swarm")
    let peers = background { client.engine.peers(id)! }
    check(peers.contains { $0.downSpeed > 0 } && peers.allSatisfy { $0.ip == "127.0.0.1" }, "list of peers: \(peers.first?.client ?? "-")")
    let advanced = background { client.engine.advancedInfo(id)! }
    check(advanced.availability > 1 && advanced.seeds > 0 && advanced.totalSeeds == 3, "availability \(advanced.availability), \(advanced.seeds) of \(advanced.totalSeeds) seeds")

    /* Pause */
    let before = now()
    client.engine.setPaused([id], true)
    check(wait(2) { client[id]!.state == .paused } && now() - before < 0.3, "pause is shown after \(Int((now() - before) * 1000)) ms")
    wait(3)
    let received = client[id]!.receivedBytes
    wait(1.5)
    check(client[id]!.state == .paused && client[id]!.receivedBytes == received && client[id]!.peers == 0, "and nothing comes in")
    let resumed = now()
    client.engine.setPaused([id], false)
    check(wait(2) { client[id]!.state == .downloading } && now() - resumed < 0.3, "resume is shown at once")
    check(wait(25) { client[id]!.receivedBytes > received + 1_000_000 }, "goes on after \(String(format: "%.1f", now() - resumed)) s")

    /* Quit and start again */
    client.add(swarm.torrent("t2"))
    check(wait(5) { client.list.count == 2 }, "second torrent")
    let second = client.list.first { $0.id != id }!.id
    client.engine.setPaused([second], true)
    client.engine.setPriority([id], 1)
    wait(1)
    let progress = client[id]!.receivedBytes
    let time = client.stop()
    check(time < 6, "stopped after \(String(format: "%.1f", time)) s")
    client = Client("download")
    check(wait(10) { client[id]?.state == .downloading || client[id]?.state == .seeding }, "the download goes on by itself")
    check(client[id]!.receivedBytes >= progress - 2_000_000, "from where it was: \(client[id]!.receivedBytes / 1000) kB, before \(progress / 1000) kB")
    check(wait(5) { client[second]?.state == .paused }, "what was paused stays paused")
    check(client[id]?.priority == 1, "the priority is kept")
    check(client.list.map(\.id) == [second, id], "newest first")
    check(wait(40) { client.finished == [id] }, "finished once")
    check(wait(5) { client[id]!.state == .seeding && client[id]!.progress == 100 }, "seeding, 100 %")
    check(client.exists(name), "the file is there")
    let copy = client.folder.appendingPathComponent("torrents/\(name).torrent")
    check((try? GRInfo(torrentData: Data(contentsOf: copy)))?.hashString == id, "a copy of the .torrent file")
    check(wait(10) { client[id]!.uploadedBytes > 0 }, "uploads")
    client.stop()

    /* It isn't reported again */
    client = Client("download")
    check(wait(10) { client[id]?.state == .seeding }, "seeding after the next start")
    wait(1)
    check(client.finished.isEmpty, "not reported as finished again")
    client.stop()
}

func testFiles() {
    let swarm = Swarm("swarm.py", [1, 4, 40, 6000], environment: ["MULTI": "1"])
    defer { swarm.stop() }
    let client = Client("files")
    client.add(swarm.torrent("t1"))
    check(wait(5) { client.list.count == 1 }, "added")
    let id = client.list[0].id
    client.engine.setFilePriorities(id, [0: .ignore, 1: .low, 3: .high])
    client.engine.setSequentialDownload(id, true)
    client.engine.setFirstLastPiecePriority(id, true)
    let info = background { client.engine.metaInfo(id)! }
    check(info.files.map(\.path) == (1...4).map { "four-files/part-\($0).bin" }, "four files")
    wait(1)
    check(background { client.engine.filePriorities(id) } == [.ignore, .low, .normal, .high], "priorities of files")
    check(wait(5) { client[id]!.sequentialDownload && client[id]!.firstLastPiecePriority }, "both switches")
    check(wait(30) { client.finished == [id] }, "finished without the first file")
    let received = background { client.engine.advancedInfo(id)!.filesReceivedBytes }
    check(received[1] == 10 << 20 && received[3] == 10 << 20 && received[0] < 10 << 20, "received \(received)")
    client.engine.setFilePriorities(id, [0: .normal])
    check(wait(5) { client[id]!.state == .downloading }, "wanted after all: downloading again")
    check(wait(25) { client[id]!.state == .seeding && client[id]!.totalBytes == 40 << 20 }, "complete")
    check(client.finished == [id], "but only reported once")

    /* Move */
    let target = client.folder.appendingPathComponent("moved")
    try! FileManager.default.createDirectory(at: target, withIntermediateDirectories: true)
    client.engine.setDownloadFolder(id, target.path)
    check(wait(10) { client.events.contains { if case .moved(id, true) = $0 { true } else { false } } }, "moved")
    check(FileManager.default.fileExists(atPath: target.path + "/four-files/part-4.bin") && !client.exists("four-files/part-4.bin"), "to the new folder")
    client.stop()
}

func testRemove() {
    let swarm = Swarm("swarm.py", [2, 4, 40, 4000])
    defer { swarm.stop() }
    let client = Client("remove")
    client.add(swarm.torrent("t1"))
    check(wait(35) { client.finished.count == 1 }, "one is complete")
    let done = client.finished[0]
    client.add(swarm.torrent("t2"))
    check(wait(35) { client.list.contains { $0.id != done && $0.receivedBytes > 1_000_000 } }, "the other has begun")
    let other = client.list.first { $0.id != done }!
    let doneName = client[done]!.name
    client.engine.delete([done], withFiles: true)
    check(wait(5) { client.list.count == 1 }, "removed")
    wait(1)
    check(client.exists(doneName), "files of a complete torrent are never deleted")
    check(!client[other.id]!.isFinished && client.exists(other.name), "the other isn't finished")
    client.engine.delete([other.id], withFiles: true)
    check(wait(5) { client.list.isEmpty }, "removed the unfinished one")
    check(wait(5) { !client.exists(other.name) }, "with its data")
    let left = try! FileManager.default.contentsOfDirectory(atPath: client.downloads.path)
    check(left == [doneName], "nothing else is left: \(left)")
    client.engine.settings.removeWhenSeeding = true
    client.add(swarm.torrent("t2"))
    check(wait(40) { client.finished.count == 2 && client.list.isEmpty }, "removed by itself when seeding begins")
    check(client.exists(other.name), "and the files are kept")
    let resume = try! FileManager.default.contentsOfDirectory(atPath: client.folder.path + "/home/resume")
    wait(1)
    check(resume.isEmpty, "no saved data is left")
    client.stop()
}

func testQueue() {
    let swarm = Swarm("swarm.py", [7, 2, 60, 300])
    defer { swarm.stop() }
    let client = Client("queue")
    for i in 1...7 { client.add(swarm.torrent("t\(i)")) }
    func count(_ state: StateCode) -> Int { client.list.filter { $0.state == state }.count }
    check(wait(20) { count(.downloading) == 4 && count(.queued) == 3 }, "4 downloading, 3 queued")
    let last = client.list.first { $0.state == .queued }!
    client.engine.setPriority([last.id], 1)
    check(wait(40) { client[last.id]!.state == .downloading }, "high priority starts first")
    check(count(.downloading) == 4, "still only 4")
    client.engine.setPaused(client.list.map(\.id), true)
    check(wait(1) { count(.paused) == 7 }, "all paused at once")
    wait(4)
    check(count(.paused) == 7, "and it stays that way")
    client.engine.setPaused(client.list.map(\.id), false)
    check(wait(20) { count(.downloading) == 4 && count(.queued) == 3 }, "all resumed")
    client.stop()
}

// MARK: - Magnet links and new torrents

func testMagnetAndCreate() {
    let port = SessionSettings.randomPort()
    let seeder = Client("seeder", overrides: ["listen_interfaces": "127.0.0.1:\(port)"])
    let source = seeder.downloads.appendingPathComponent("My folder")
    makeFile(source.appendingPathComponent("video.mkv"), megabytes: 12)
    makeFile(source.appendingPathComponent("sub/text.nfo"), megabytes: 1)
    try! Data("x".utf8).write(to: source.appendingPathComponent(".DS_Store"))
    for version in TorrentCreator.Version.allCases {
        let target = seeder.folder.appendingPathComponent("new\(version.rawValue).torrent")
        var creator = TorrentCreator(source: source, target: target)
        creator.version = version
        creator.comment = "A comment \(version)"
        creator.skipFiles = version == .v1Only ? ".NFO | .srt" : ""
        let progress = Locked(0)
        do { try creator.build { p in progress.use { $0 = max($0, p) } } } catch { check(false, "\(error)"); continue }
        let data = try! Data(contentsOf: target)
        let info = MetaInfo(try! GRInfo(torrentData: data))
        check(info.files.count == (version == .v1Only ? 1 : 2) && info.createdBy == "GreenRoom \(App.version)" && info.comment == creator.comment, "\(version): \(info.files.map(\.path)), \(info.fileCount) entries, \(progress.copy) %")
        let result = background { () -> Result<String, AddError>? in
            let answer = Locked<Result<String, AddError>?>(nil)
            seeder.engine.addTorrentFile(at: target, folder: seeder.downloads.path) { a in answer.use { $0 = a } }
            while answer.copy == nil { usleep(10000) }
            return answer.copy
        }
        check((try? result!.get()) == "My folder", "seeding")
        check(wait(15) { seeder[info.hash]?.state == .seeding }, "found all data")

        let client = Client("magnet\(version.rawValue)")
        let kind = version == .v2Only ? "urn:btmh:1220" + (try! GRInfo(torrentData: data)).hashV2! : "urn:btih:" + info.hash
        let added = client.magnet("magnet:?xt=\(kind)&x.pe=127.0.0.1:\(port)")
        check((try? added.get()) != nil, "magnet added: \(added)")
        check(wait(3) { client.list.count == 1 && [.downloadingMetadata, .downloading, .seeding].contains(client.list[0].state) }, "in the list")
        check(wait(30) { client.list.first?.name == "My folder" }, "name from the metadata")
        check(wait(30) { client.finished.count == 1 }, "finished")
        check(client.exists("My folder/video.mkv") && !client.exists("My folder/.DS_Store"), "files")
        check(wait(3) { FileManager.default.fileExists(atPath: client.folder.path + "/torrents/My folder.torrent") }, ".torrent file saved")
        check(client.magnet("magnet:?xt=\(kind)") == .failure(.alreadyExists("My folder")), "the same magnet again")
        client.stop()
        let again = Client("magnet\(version.rawValue)")
        check(wait(10) { again.list.first?.state == .seeding }, "seeding after a restart")
        again.stop()
        seeder.engine.delete([info.hash], withFiles: false)
        wait(5) { seeder.list.isEmpty }
    }
    let client = Client("magnetwait")
    check(client.magnet("magnet:?xt=nothing") == .failure(.wrongMagnet), "a wrong magnet link")
    let hash = String(repeating: "ab", count: 20)
    check((try? client.magnet("magnet:?xt=urn:btih:\(hash)&dn=Some+name").get()) == "Some name", "a magnet with a name")
    client.engine.setPaused([hash], true)
    wait(1)
    client.stop()
    let again = Client("magnetwait")
    check(wait(5) { again[hash]?.state == .paused && again[hash]?.name == "Some name" }, "without metadata and paused after a restart")
    again.engine.setPaused([hash], false)
    check(wait(5) { again[hash]?.state == .downloadingMetadata }, "waiting for metadata")
    again.engine.delete([hash], withFiles: true)
    check(wait(5) { again.list.isEmpty }, "removed")
    again.stop()
    var wrong = TorrentCreator(source: source, target: seeder.folder.appendingPathComponent("wrong.torrent"))
    wrong.trackers = "http://ok.org/announce\nnonsense here"
    do { try wrong.build { _ in }; check(false, "wrong tracker") } catch { check(error as? TorrentCreator.Failure == .wrongTracker("nonsense here"), "a wrong tracker is reported") }
    seeder.stop()
}

// MARK: - Encryption

func testEncryption() {
    let swarm = Swarm("enc_swarm.py", [60, 1500])
    defer { swarm.stop() }
    struct Stats: Decodable { let plain_handshakes, encrypted_handshakes, open, kB: Int }
    func stats() -> (plain: Stats, encrypted: Stats) {
        let all = try! JSONDecoder().decode([String: Stats].self, from: Data(swarm.stats.utf8))
        return (all["plain_peer"]!, all["encrypted_peer"]!)
    }
    let client = Client("encryption") { $0.requireEncryption = true }
    client.add(swarm.torrent("t"))
    check(wait(20) { stats().encrypted.kB > 1000 }, "the encrypted peer sends")
    wait(4)
    check(stats().plain.kB == 0 && stats().plain.plain_handshakes == 0, "the unencrypted one is never called without encryption")
    let id = client.list[0].id
    check(background { client.engine.peers(id)! }.filter { $0.security == .encrypted }.count == 1, "shown as encrypted")
    client.engine.settings.requireEncryption = false
    check(wait(25) { stats().plain.kB > 500 }, "not required anymore: both send")
    check(stats().encrypted.plain_handshakes == 0 || stats().encrypted.open == 1, "the other stays encrypted")
    client.engine.settings.requireEncryption = true
    check(wait(10) { stats().plain.open == 0 }, "required again: the unencrypted connection is closed")
    let before = stats().encrypted.kB
    check(wait(20) { stats().encrypted.kB > before + 1000 }, "and the encrypted one goes on")
    client.stop()
}

// MARK: - Recovery

func testStall() {
    var swarm = Swarm("swarm.py", [1, 4, 120, 2000])
    let client = Client("stall", minute: 1.5)
    client.add(swarm.torrent("t1"))
    check(wait(25) { (client.list.first?.receivedBytes ?? 0) > 2_000_000 }, "downloading")
    let id = client.list[0].id
    swarm.stop()
    check(wait(25) { client[id]!.stalled }, "stalled after the peers are gone")
    check(client[id]!.peerSearch != .none, "looking for peers")
    check(wait(35) { client[id]!.peerSearch == .noAnswer || client[id]!.peerSearch == .peersFound }, "result: \(client[id]!.peerSearch)")
    let received = client[id]!.receivedBytes
    swarm = Swarm("swarm.py", [1, 4, 120, 2000], ports: swarm.ports)
    check(wait(60) { client[id]!.receivedBytes > received + 1_000_000 }, "goes on by itself when they are back")
    check(wait(6) { !client[id]!.stalled }, "not stalled anymore")
    /* The recovery notices it within 5 seconds, and then clears the result of its own search */
    wait(6)
    client.engine.forceAnnounce([id])
    check(wait(2) { client[id]!.peerSearch == .searching }, "force announce shows the search")
    check(wait(35) { client[id]!.peerSearch != .searching } && client[id]!.peerSearch == .peersFound, "and its result: \(client[id]!.peerSearch), \(client[id]!.state), \(background { client.engine.trackers(id)! }.map(\.status))")
    check(wait(20) { client[id]!.peerSearch == .none }, "which goes away")
    /* Waking up */
    let wake = client[id]!.receivedBytes
    client.engine.wake()
    check(wait(20) { client[id]!.receivedBytes > wake + 6_000_000 }, "goes on after waking up: \(wake) then \(client[id]!.receivedBytes) of \(client[id]!.totalBytes), \(client[id]!.state)")
    client.stop()
    swarm.stop()
}

func testComplete() {
    let swarm = Swarm("swarm.py", [2, 4, 20, 4000])
    defer { swarm.stop() }
    var client = Client("complete") { $0.shutdownWhenComplete = true }
    client.add(swarm.torrent("t1"))
    client.add(swarm.torrent("t2"))
    check(wait(5) { client.list.count == 2 }, "two torrents")
    let paused = client.list[0].id
    client.engine.setPaused([paused], true)
    wait(4)
    check(client.completed == 0, "not while one is downloading")
    check(wait(35) { client.finished.count == 1 }, "finished")
    check(wait(6) { client.completed == 1 }, "all complete, paused ones don't count")
    client.stop()
    client = Client("complete") { $0.shutdownWhenComplete = true }
    check(wait(10) { client.list.contains { $0.state == .seeding } }, "started again")
    wait(5)
    check(client.completed == 0, "opening the app with nothing to do isn't finishing")
    client.stop()
}

func testRecheck() {
    let swarm = Swarm("swarm.py", [1, 4, 40, 8000])
    defer { swarm.stop() }
    let client = Client("recheck")
    client.add(swarm.torrent("t1"))
    check(wait(30) { client.finished.count == 1 }, "finished")
    let id = client.finished[0]
    let file = client.downloads.appendingPathComponent(client[id]!.name)
    let handle = try! FileHandle(forWritingTo: file)
    try! handle.seek(toOffset: 5 << 20)
    try! handle.write(contentsOf: Data(count: 3 << 20))
    try! handle.close()
    client.engine.forceRecheck([id])
    check(wait(10) { client[id]!.state == .downloading }, "the damage is found and downloaded again")
    let start = now()
    check(wait(20) { client[id]!.state == .seeding }, "repaired after \(String(format: "%.1f", now() - start)) s")
    client.engine.setPaused([id], true)
    check(wait(3) { client[id]!.state == .finished }, "paused and finished")
    wait(2)
    client.engine.forceRecheck([id])
    wait(5)
    check(client[id]!.state == .finished && client[id]!.progress == 100, "a paused torrent is checked and stays paused: \(client[id]!.state)")
    check(client.finished.count == 1, "never reported again")
    client.stop()
    /* The file is gone */
    try! FileManager.default.removeItem(at: file)
    let again = Client("recheck")
    check(wait(10) { again[id]?.error != nil }, "a missing file is reported: \(again[id]?.error ?? "")")
    again.stop()
}

// MARK: - Speed

func testUploadLimit() {
    let swarm = Swarm("swarm.py", [1, 20, 600, 12000, "take"])
    defer { swarm.stop() }
    let client = Client("overhead") { $0.maxUploadSpeed = 25_000 }
    client.add(swarm.torrent("t1"))
    wait(24)
    var speeds: [Int64] = []
    let taken = swarm.stats
    for _ in 0..<16 { wait(1); speeds.append(client.list[0].downloadSpeed / 1000) }
    print("     ", taken, "→", swarm.stats, speeds)
    check(speeds.suffix(8).reduce(0, +) / 8 > 9000, "a low upload limit doesn't slow the download down")
    func mb(_ s: String) -> Double { Double(s.components(separatedBy: "taken ")[1].dropLast(2))! }
    let rate = (mb(swarm.stats) - mb(taken)) * 1000 / 16
    check(rate < 32 && rate > 5, "upload \(Int(rate)) kB/s with a limit of 25")
    client.stop()
}

func testMixedSwarm() {
    let swarm = Swarm("utp_swarm.py", [])
    defer { swarm.stop() }
    let client = Client("mixed") { $0.maxUploadSpeed = 25_000 }
    client.add(swarm.torrent("t"))
    var speeds: [Int64] = []
    for _ in 0..<40 { wait(1); speeds.append((client.list.first?.downloadSpeed ?? 0) / 1000) }
    print("     ", swarm.stats, speeds)
    check(speeds.suffix(10).reduce(0, +) / 10 > 2000, "slow uTP peers don't slow the fast ones down")
    client.stop()
}
