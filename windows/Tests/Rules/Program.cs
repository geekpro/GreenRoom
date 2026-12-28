using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using GreenRoom.Engine;

// The same tests as in macos/Tests/main.swift
internal static partial class Tests
{
    private static int Main(string[] args)
    {
        Console.OutputEncoding = new UTF8Encoding(false);
        var tests = new (string Name, Action Test)[]
        {
            ("rules", TestRules), ("download", TestDownload), ("files", TestFiles), ("remove", TestRemove), ("queue", TestQueue),
            ("magnet", TestMagnetAndCreate), ("encryption", TestEncryption), ("stall", TestStall), ("complete", TestComplete),
            ("recheck", TestRecheck), ("overhead", TestUploadLimit), ("mixed", TestMixedSwarm)
        };
        var wanted = args.ToList();
        if (wanted.Contains("--list")) { foreach (var t in tests) Console.WriteLine(t.Name); return 0; }
        if (wanted.Remove("-v")) Log.ToConsole = true;
        foreach (var (name, test) in tests)
        {
            if (wanted.Count > 0 && !wanted.Contains(name)) continue;
            Console.WriteLine($"== {name}");
            try { test(); } catch (Exception e) { Check(false, $"{e}"); }
        }
        try { Directory.Delete(Root, true); } catch (Exception) { }
        Console.WriteLine(failures == 0 ? "ALL PASSED" : $"{failures} FAILED");
        return failures == 0 ? 0 : 1;
    }

    /* Without the network */

    private static void TestRules()
    {
        string hash = string.Concat(Enumerable.Repeat("a1", 20));
        Check(Link.Parse($" {hash}\n") == new Link(true, $"magnet:?xt=urn:btih:{hash}"), "a bare hash is a magnet link");
        Check(Link.Parse($"MAGNET:?xt=urn:btih:{hash}") == new Link(true, $"MAGNET:?xt=urn:btih:{hash}"), "capital letters");
        Check(Link.Parse("example.org/a.torrent") == new Link(false, "http://example.org/a.torrent"), "a link without http");
        Check(Link.Parse("") == null && Link.Parse("ftp://example.org/a") == null && Link.Parse("hello world") == null, "wrong links");
        Check(Link.TrackerAddress("udp://tracker.example.org:1337/announce") != null, "a tracker");
        Check(Link.TrackerAddress("ftp://x.org") == null && Link.TrackerAddress("not a tracker") == null, "wrong trackers");
        foreach (var (address, ok) in new[] { ("8.8.8.8", true), ("10.1.2.3", false), ("172.20.0.1", false), ("192.168.1.1", false),
                     ("100.64.0.1", false), ("127.0.0.1", false), ("0.0.0.0", false), ("169.254.1.1", false), ("[::1]", false), ("[fe80::1]", false),
                     ("[fd00::1]", false), ("[::ffff:192.168.0.1]", false), ("[2606:4700::1111]", true), ("224.0.0.1", false), ("localhost", false) })
            Check(LinkFetcher.IsAllowed(new Uri($"http://{address}/x")) == ok, $"{address} {(ok ? "allowed" : "refused")}");
        Check(Math.Abs(TorrentDownload.Availability(new long[] { 2, 1, 1, 0 }) - 0.75) < 1e-9, "availability 0.75");
        Check(Math.Abs(TorrentDownload.Availability(new long[] { 2, 1, 1, 1 }) - 1.25) < 1e-9, "availability 1.25");
        Check(TorrentEngine.FileName("../a/b:c") == "_a_b_c", $"a name with slashes: {TorrentEngine.FileName("../a/b:c")}");
        Check(TorrentEngine.FileName("...") == "torrent" && Encoding.UTF8.GetByteCount(TorrentEngine.FileName(new string('ü', 300))) <= 180, "odd names");
        Check(TorrentEngine.FileName("con.txt") == "_con.txt" && TorrentEngine.FileName("What? <1>. ") == "What_ _1_", "names that Windows refuses");
        var overhead = new UploadOverhead();
        Check(!overhead.Update(0, 0, 0) && overhead.Allowance == 12000, "allowance at the start");
        Check(overhead.Update(40000, 10000, 1) && overhead.Allowance == 42000, "allowance grows at once");
        overhead.Update(40000, 10000, 2);
        Check(overhead.Update(40000, 10000, 3) && overhead.Allowance == 35160, "and falls slowly");
        Check(SessionSettings.IsPortFree(SessionSettings.RandomPort()), "a free port");
        foreach (var name in SessionSettings.StartValues().Keys.Concat(new SessionSettings().Values(0).Keys).Append("min_reconnect_time"))
            if (!GRSession.IsKnownSetting(name)) Check(false, $"the engine knows {name}");
        Console.WriteLine($"         libtorrent {TorrentEngine.LibraryVersion}, {System.Runtime.InteropServices.RuntimeInformation.ProcessArchitecture}");

        string folder = Path.Combine(Root, "places");
        var places = new Places(folder);
        var settings = new Settings(Path.Combine(folder, "settings.json"));
        Check(settings.MaxUploadSpeed == 25_000 && settings.UiMode == Settings.Mode.Dark && settings.UseRandomPort && settings.RefreshInterval == 2000, "defaults");
        settings.DownloadFolder = "C:\\Größe \"x\" 日本";
        settings.TileSize = Settings.Tile.Compact;
        settings.FinishedSound = false;
        settings = new Settings(Path.Combine(folder, "settings.json"));
        Check(settings.DownloadFolder == "C:\\Größe \"x\" 日本" && settings.TileSize == Settings.Tile.Compact && !settings.FinishedSound, "settings are kept");
        var store = new Store(places);
        store.Add(new Torrent { Id = "b", Name = "Zwei 日本", DateAdded = 2, Magnet = "magnet:?x" });
        store.Add(new Torrent { Id = "a", Name = "Eins", DateAdded = 1, Priority = -1 });
        store.Update("a", t => t.ManuallyPaused = true);
        store.WaitUntilSaved();
        store = new Store(places);
        Check(store.All.Select(t => t.Id).SequenceEqual(new[] { "a", "b" }) && store["a"]!.ManuallyPaused && store["a"]!.Priority == -1
              && store["b"]!.Name == "Zwei 日本" && store["b"]!.Magnet == "magnet:?x" && store["b"]!.Error == null, "the list is kept");
        File.WriteAllText(Path.Combine(folder, "torrents.json"), "[{\"Id\": broken");
        store = new Store(places);
        Check(store.All.Length == 0 && Directory.GetFiles(folder, "torrents_unreadable_*").Length == 1, "a broken list is put aside, not overwritten");

        string downloads = Path.Combine(Root, "delete"), deep = Path.Combine(downloads, "A", "B");
        Directory.CreateDirectory(deep);
        foreach (string f in new[] { Path.Combine(deep, "one.bin"), Path.Combine(deep, "Thumbs.db"), Path.Combine(downloads, "A", "keep.txt") }) File.WriteAllText(f, "x");
        DownloadedFiles.Delete(DownloadedFiles.List(new[] { "A/B/one.bin", "a\\b\\ONE.bin" }, downloads), downloads);
        Check(!Directory.Exists(deep) && File.Exists(Path.Combine(downloads, "A", "keep.txt")), "empty folders go, others stay");

        var tree = new FileTree(new[] { new TorrentFile(0, "T\\b.txt", 10), new TorrentFile(1, "T\\sub\\c.txt", 30), new TorrentFile(2, "T\\A.txt", 60) });
        tree.Update(new[] { FilePriority.Normal, FilePriority.Normal, FilePriority.Normal });
        Check(tree.Items.Length == 1 && tree.Items[0].Size == 100 && !tree.Items[0].IsFile && !tree.HasParent, "one folder at the top");
        tree.Enter("T");
        Check(tree.Items.Select(i => i.Name).SequenceEqual(new[] { "A.txt", "b.txt", "sub" }) && tree.HasParent, "its contents");
        tree.Set(tree.Indexes(new[] { "sub" }), FilePriority.Ignore);
        tree.Up();
        Check(tree.Items[0].Priority == null && tree.SelectedSize == 70, "mixed priorities");
    }

    /* Downloading */

    private static void TestDownload()
    {
        using var swarm = new Swarm("swarm.py", "2 6 40 8000 take");
        var client = new Client("download");
        string name = client.Add(swarm.Torrent("t1")).Name;
        Check(name == "debian-like-netinst-test-1.iso", $"added at once: {name}");
        Check(Wait(5, () => client.List.Length == 1), "in the list");
        string id = client.List[0].Id;
        /* These peers don't know encryption, and the first 15 seconds are only for those who do */
        Check(Wait(25, () => client[id]!.State == StateCode.Downloading && client[id]!.DownloadSpeed > 1_000_000), $"downloading: {client[id]!.DownloadSpeed / 1000} kB/s");
        var twice = client.Add(swarm.Torrent("t1"));
        Check(twice.Problem == AddProblem.AlreadyExists && twice.Name == name, "adding again is reported");
        Check(client.Add(Encoding.ASCII.GetBytes("hello")).Problem == AddProblem.WrongFile, "a wrong file is reported");
        Check(client.Add(Path.Combine(Root, "nothing.torrent")).Problem == AddProblem.MissingFile, "a missing file is reported");
        var trackers = Background(() => client.Engine.Trackers(id)!);
        Check(trackers.Length == 1 && trackers[0].Status == TrackerInfo.Condition.Working, "tracker works");
        Check(client[id]!.Peers > 2, $"{client[id]!.Peers} peers, {client[id]!.TotalPeers} in the swarm");
        var peers = Background(() => client.Engine.Peers(id)!);
        Check(peers.Any(p => p.DownSpeed > 0) && peers.All(p => p.Ip == "127.0.0.1"), $"list of peers: {peers.FirstOrDefault()?.Client}");
        var advanced = Background(() => client.Engine.AdvancedInfo(id)!);
        Check(advanced.Availability > 1 && advanced.Seeds > 0 && advanced.TotalSeeds == 3, $"availability {advanced.Availability:0.00}, {advanced.Seeds} of {advanced.TotalSeeds} seeds");

        /* Pause */
        double before = Clock.Now;
        client.Engine.SetPaused(new[] { id }, true);
        Check(Wait(2, () => client[id]!.State == StateCode.Paused) && Clock.Now - before < 0.3, $"pause is shown after {(Clock.Now - before) * 1000:0} ms");
        Wait(3);
        long received = client[id]!.ReceivedBytes;
        Wait(1.5);
        Check(client[id]!.State == StateCode.Paused && client[id]!.ReceivedBytes == received && client[id]!.Peers == 0, "and nothing comes in");
        double resumed = Clock.Now;
        client.Engine.SetPaused(new[] { id }, false);
        Check(Wait(2, () => client[id]!.State == StateCode.Downloading) && Clock.Now - resumed < 0.3, "resume is shown at once");
        Check(Wait(25, () => client[id]!.ReceivedBytes > received + 1_000_000), $"goes on after {Clock.Now - resumed:0.0} s");

        /* Quit and start again */
        client.Add(swarm.Torrent("t2"));
        Check(Wait(5, () => client.List.Length == 2), "second torrent");
        string second = client.List.First(t => t.Id != id).Id;
        client.Engine.SetPaused(new[] { second }, true);
        client.Engine.SetPriority(new[] { id }, 1);
        Wait(1);
        long progress = client[id]!.ReceivedBytes;
        double time = client.Stop();
        Check(time < 6, $"stopped after {time:0.0} s");
        client = new Client("download");
        Check(Wait(10, () => client[id]?.State is StateCode.Downloading or StateCode.Seeding), "the download goes on by itself");
        /* Each of the 6 peers can be in the middle of a piece of 512 KiB, which starts over */
        Check(client[id]!.ReceivedBytes >= progress - 6 * 524_288, $"from where it was: {client[id]!.ReceivedBytes / 1000} kB, before {progress / 1000} kB");
        Check(Wait(5, () => client[second]?.State == StateCode.Paused), "what was paused stays paused");
        Check(client[id]?.Priority == 1, "the priority is kept");
        Check(client.List.Select(t => t.Id).SequenceEqual(new[] { second, id }), "newest first");
        Check(Wait(40, () => client.Finished.SequenceEqual(new[] { id })), "finished once");
        Check(Wait(5, () => client[id]!.State == StateCode.Seeding && client[id]!.Progress == 100), "seeding, 100 %");
        Check(client.Exists(name), "the file is there");
        string copy = Path.Combine(client.Folder, "torrents", name + ".torrent");
        Check(File.Exists(copy) && GRInfo.Read(File.ReadAllBytes(copy)).HashString == id, "a copy of the .torrent file");
        Check(Wait(10, () => client[id]!.UploadedBytes > 0), "uploads");
        client.Stop();

        /* It isn't reported again */
        client = new Client("download");
        Check(Wait(10, () => client[id]?.State == StateCode.Seeding), "seeding after the next start");
        Wait(1);
        Check(client.Finished.Count == 0, "not reported as finished again");
        client.Stop();
    }

    private static void TestFiles()
    {
        using var swarm = new Swarm("swarm.py", "1 4 40 6000", multi: "1");
        var client = new Client("files");
        client.Add(swarm.Torrent("t1"));
        Check(Wait(5, () => client.List.Length == 1), "added");
        string id = client.List[0].Id;
        client.Engine.SetFilePriorities(id, new() { [0] = FilePriority.Ignore, [1] = FilePriority.Low, [3] = FilePriority.High });
        client.Engine.SetSequentialDownload(id, true);
        client.Engine.SetFirstLastPiecePriority(id, true);
        var info = Background(() => client.Engine.MetaInfo(id)!);
        Check(info.Files.Select(f => f.Path.Replace('\\', '/')).SequenceEqual(new[] { 1, 2, 3, 4 }.Select(i => $"four-files/part-{i}.bin")), "four files");
        Wait(1);
        Check(Background(() => client.Engine.FilePriorities(id)).SequenceEqual(new[] { FilePriority.Ignore, FilePriority.Low, FilePriority.Normal, FilePriority.High }), "priorities of files");
        Check(Wait(5, () => client[id]!.SequentialDownload && client[id]!.FirstLastPiecePriority), "both switches");
        Check(Wait(30, () => client.Finished.SequenceEqual(new[] { id })), "finished without the first file");
        var received = Background(() => client.Engine.AdvancedInfo(id)!.FilesReceivedBytes);
        Check(received[1] == 10 << 20 && received[3] == 10 << 20 && received[0] < 10 << 20, $"received {string.Join(", ", received)}");
        client.Engine.SetFilePriorities(id, new() { [0] = FilePriority.Normal });
        Check(Wait(5, () => client[id]!.State == StateCode.Downloading), "wanted after all: downloading again");
        Check(Wait(25, () => client[id]!.State == StateCode.Seeding && client[id]!.TotalBytes == 40 << 20), "complete");
        Check(client.Finished.SequenceEqual(new[] { id }), "but only reported once");

        /* Move */
        string target = Path.Combine(client.Folder, "moved ü 日本");
        Directory.CreateDirectory(target);
        client.Engine.SetDownloadFolder(id, target);
        Check(Wait(10, () => client.Events.Contains(new EngineEvent(EngineEventType.Moved, id))), "moved");
        Check(File.Exists(Path.Combine(target, "four-files", "part-4.bin")) && !client.Exists("four-files\\part-4.bin"), "to the new folder");
        client.Stop();
    }

    private static void TestRemove()
    {
        using var swarm = new Swarm("swarm.py", "2 4 40 4000");
        var client = new Client("remove");
        client.Add(swarm.Torrent("t1"));
        Check(Wait(35, () => client.Finished.Count == 1), "one is complete");
        string done = client.Finished[0];
        client.Add(swarm.Torrent("t2"));
        Check(Wait(35, () => client.List.Any(t => t.Id != done && t.ReceivedBytes > 1_000_000)), "the other has begun");
        var other = client.List.First(t => t.Id != done);
        string doneName = client[done]!.Name;
        client.Engine.Delete(new[] { done }, true);
        Check(Wait(5, () => client.List.Length == 1), "removed");
        Wait(1);
        Check(client.Exists(doneName), "files of a complete torrent are never deleted");
        Check(!client[other.Id]!.IsFinished && client.Exists(other.Name), "the other isn't finished");
        client.Engine.Delete(new[] { other.Id }, true);
        Check(Wait(5, () => client.List.Length == 0), "removed the unfinished one");
        Check(Wait(5, () => !client.Exists(other.Name)), "with its data");
        var left = Directory.GetFileSystemEntries(client.Downloads).Select(Path.GetFileName).ToArray();
        Check(left.SequenceEqual(new[] { doneName }), $"nothing else is left: {string.Join(", ", left)}");
        client.Engine.Settings.RemoveWhenSeeding = true;
        client.Add(swarm.Torrent("t2"));
        Check(Wait(40, () => client.Finished.Count == 2 && client.List.Length == 0), "removed by itself when seeding begins");
        Check(client.Exists(other.Name), "and the files are kept");
        Check(Wait(3, () => Directory.GetFiles(Path.Combine(client.Folder, "home", "resume")).Length == 0), "no saved data is left");
        client.Stop();
    }

    private static void TestQueue()
    {
        using var swarm = new Swarm("swarm.py", "7 2 60 300");
        var client = new Client("queue");
        for (int i = 1; i <= 7; i++) client.Add(swarm.Torrent($"t{i}"));
        int Count(StateCode state) => client.List.Count(t => t.State == state);
        Check(Wait(20, () => Count(StateCode.Downloading) == 4 && Count(StateCode.Queued) == 3), "4 downloading, 3 queued");
        var last = client.List.First(t => t.State == StateCode.Queued);
        client.Engine.SetPriority(new[] { last.Id }, 1);
        Check(Wait(40, () => client[last.Id]!.State == StateCode.Downloading), "high priority starts first");
        Check(Count(StateCode.Downloading) == 4, "still only 4");
        var all = client.List.Select(t => t.Id).ToArray();
        client.Engine.SetPaused(all, true);
        Check(Wait(1, () => Count(StateCode.Paused) == 7), "all paused at once");
        Wait(4);
        Check(Count(StateCode.Paused) == 7, "and it stays that way");
        client.Engine.SetPaused(all, false);
        Check(Wait(20, () => Count(StateCode.Downloading) == 4 && Count(StateCode.Queued) == 3), "all resumed");
        client.Stop();
    }

    /* Magnet links and new torrents */

    private static void TestMagnetAndCreate()
    {
        int port = SessionSettings.RandomPort();
        var seeder = new Client("seeder", overrides: new() { ["listen_interfaces"] = $"127.0.0.1:{port}" });
        string source = Path.Combine(seeder.Downloads, "My folder");
        MakeFile(Path.Combine(source, "video.mkv"), 12);
        MakeFile(Path.Combine(source, "sub", "text.nfo"), 1);
        File.WriteAllText(Path.Combine(source, "Thumbs.db"), "x");
        foreach (TorrentCreator.Kind version in Enum.GetValues(typeof(TorrentCreator.Kind)))
        {
            string target = Path.Combine(seeder.Folder, $"new{version}.torrent");
            var creator = new TorrentCreator { Source = source, Target = target, Version = version, Comment = $"A comment {version} ü",
                SkipFiles = version == TorrentCreator.Kind.V1Only ? ".NFO | .srt" : "" };
            int progress = 0;
            creator.Build(p => progress = Math.Max(progress, p));
            var raw = GRInfo.Read(File.ReadAllBytes(target));
            var info = new MetaInfo(raw);
            Check(info.Files.Length == (version == TorrentCreator.Kind.V1Only ? 1 : 2) && info.CreatedBy == $"GreenRoom {App.Version}" && info.Comment == creator.Comment,
                $"{version}: {string.Join(", ", info.Files.Select(f => f.Path))}, {info.FileCount} entries, {progress} %");
            Check(seeder.Add(target, seeder.Downloads).Name == "My folder", "seeding");
            Check(Wait(15, () => seeder[info.Hash]?.State == StateCode.Seeding), "found all data");

            var client = new Client($"magnet{version}");
            string kind = version == TorrentCreator.Kind.V2Only ? "urn:btmh:1220" + raw.HashV2 : "urn:btih:" + info.Hash;
            var added = client.Magnet($"magnet:?xt={kind}&x.pe=127.0.0.1:{port}");
            Check(added.Problem == null, $"magnet added: {added.Name}");
            Check(Wait(3, () => client.List.Length == 1 && client.List[0].State is StateCode.DownloadingMetadata or StateCode.Downloading or StateCode.Seeding), "in the list");
            Check(Wait(30, () => client.List.FirstOrDefault()?.Name == "My folder"), "name from the metadata");
            Check(Wait(30, () => client.Finished.Count == 1), "finished");
            Check(client.Exists("My folder\\video.mkv") && !client.Exists("My folder\\Thumbs.db"), "files");
            Check(Wait(3, () => File.Exists(Path.Combine(client.Folder, "torrents", "My folder.torrent"))), ".torrent file saved");
            var twice = client.Magnet($"magnet:?xt={kind}");
            Check(twice.Problem == AddProblem.AlreadyExists && twice.Name == "My folder", "the same magnet again");
            client.Stop();
            var again = new Client($"magnet{version}");
            Check(Wait(10, () => again.List.FirstOrDefault()?.State == StateCode.Seeding), "seeding after a restart");
            again.Stop();
            seeder.Engine.Delete(new[] { info.Hash }, false);
            Wait(5, () => seeder.List.Length == 0);
        }
        var waiting = new Client("magnetwait");
        Check(waiting.Magnet("magnet:?xt=nothing").Problem == AddProblem.WrongMagnet, "a wrong magnet link");
        string hash = string.Concat(Enumerable.Repeat("ab", 20));
        Check(waiting.Magnet($"magnet:?xt=urn:btih:{hash}&dn=Some+name").Name == "Some name", "a magnet with a name");
        waiting.Engine.SetPaused(new[] { hash }, true);
        Wait(1);
        waiting.Stop();
        waiting = new Client("magnetwait");
        Check(Wait(5, () => waiting[hash]?.State == StateCode.Paused && waiting[hash]?.Name == "Some name"), "without metadata and paused after a restart");
        waiting.Engine.SetPaused(new[] { hash }, false);
        Check(Wait(5, () => waiting[hash]?.State == StateCode.DownloadingMetadata), "waiting for metadata");
        waiting.Engine.Delete(new[] { hash }, true);
        Check(Wait(5, () => waiting.List.Length == 0), "removed");
        waiting.Stop();
        try
        {
            new TorrentCreator { Source = source, Target = Path.Combine(seeder.Folder, "wrong.torrent"), Trackers = "http://ok.org/announce\nnonsense here" }.Build(_ => { });
            Check(false, "wrong tracker");
        }
        catch (TorrentCreator.Failure e) { Check(e.Problem == TorrentCreator.Problem.WrongTracker && e.Message == "nonsense here", "a wrong tracker is reported"); }
        seeder.Stop();
    }

    /* Encryption */

    private static void TestEncryption()
    {
        using var swarm = new Swarm("enc_swarm.py", "60 1500");
        /* {"plain_peer": {"plain_handshakes": 0, ...}, "encrypted_peer": {...}} */
        int Stat(string peer, string value) =>
            int.Parse(Regex.Match(swarm.Stats, $"\"{peer}\":\\s*{{[^}}]*\"{value}\":\\s*(\\d+)").Groups[1].Value);
        var client = new Client("encryption", settings: s => s.RequireEncryption = true);
        client.Add(swarm.Torrent("t"));
        Check(Wait(20, () => Stat("encrypted_peer", "kB") > 1000), "the encrypted peer sends");
        Wait(4);
        Check(Stat("plain_peer", "kB") == 0 && Stat("plain_peer", "plain_handshakes") == 0, "the unencrypted one is never called without encryption");
        string id = client.List[0].Id;
        Check(Background(() => client.Engine.Peers(id)!).Count(p => p.Security == PeerInfo.Safety.Encrypted) == 1, "shown as encrypted");
        client.Engine.Settings.RequireEncryption = false;
        Check(Wait(25, () => Stat("plain_peer", "kB") > 500), "not required anymore: both send");
        Check(Stat("encrypted_peer", "plain_handshakes") == 0 || Stat("encrypted_peer", "open") == 1, "the other stays encrypted");
        client.Engine.Settings.RequireEncryption = true;
        Check(Wait(10, () => Stat("plain_peer", "open") == 0), "required again: the unencrypted connection is closed");
        int before = Stat("encrypted_peer", "kB");
        Check(Wait(20, () => Stat("encrypted_peer", "kB") > before + 1000), "and the encrypted one goes on");
        client.Stop();
    }

    /* Recovery */

    private static void TestStall()
    {
        var swarm = new Swarm("swarm.py", "1 4 120 2000");
        var client = new Client("stall", 1.5);
        client.Add(swarm.Torrent("t1"));
        Check(Wait(25, () => client.List.FirstOrDefault()?.ReceivedBytes > 2_000_000), "downloading");
        string id = client.List[0].Id;
        swarm.Dispose();
        Check(Wait(25, () => client[id]!.Stalled), "stalled after the peers are gone");
        Check(client[id]!.PeerSearch != PeerSearch.None, "looking for peers");
        Check(Wait(35, () => client[id]!.PeerSearch is PeerSearch.NoAnswer or PeerSearch.PeersFound), $"result: {client[id]!.PeerSearch}");
        long received = client[id]!.ReceivedBytes;
        using var back = new Swarm("swarm.py", "1 4 120 2000", swarm.Port);
        Check(Wait(60, () => client[id]!.ReceivedBytes > received + 1_000_000), "goes on by itself when they are back");
        Check(Wait(6, () => !client[id]!.Stalled), "not stalled anymore");
        /* The recovery notices it within 5 seconds, and then clears the result of its own search */
        Wait(6);
        client.Engine.ForceAnnounce(new[] { id });
        Check(Wait(2, () => client[id]!.PeerSearch == PeerSearch.Searching), "force announce shows the search");
        Check(Wait(35, () => client[id]!.PeerSearch != PeerSearch.Searching) && client[id]!.PeerSearch == PeerSearch.PeersFound, $"and its result: {client[id]!.PeerSearch}");
        Check(Wait(20, () => client[id]!.PeerSearch == PeerSearch.None), "which goes away");
        /* Waking up */
        long wake = client[id]!.ReceivedBytes;
        client.Engine.Wake();
        Check(Wait(20, () => client[id]!.ReceivedBytes > wake + 6_000_000), $"goes on after waking up: {wake} then {client[id]!.ReceivedBytes} of {client[id]!.TotalBytes}");
        client.Stop();
    }

    private static void TestComplete()
    {
        using var swarm = new Swarm("swarm.py", "2 4 20 4000");
        var client = new Client("complete", settings: s => s.ShutdownWhenComplete = true);
        client.Add(swarm.Torrent("t1"));
        client.Add(swarm.Torrent("t2"));
        Check(Wait(5, () => client.List.Length == 2), "two torrents");
        client.Engine.SetPaused(new[] { client.List[0].Id }, true);
        Wait(4);
        Check(client.Completed == 0, "not while one is downloading");
        Check(Wait(35, () => client.Finished.Count == 1), "finished");
        Check(Wait(6, () => client.Completed == 1), "all complete, paused ones don't count");
        client.Stop();
        client = new Client("complete", settings: s => s.ShutdownWhenComplete = true);
        Check(Wait(10, () => client.List.Any(t => t.State == StateCode.Seeding)), "started again");
        Wait(5);
        Check(client.Completed == 0, "opening the app with nothing to do isn't finishing");
        client.Stop();
    }

    private static void TestRecheck()
    {
        using var swarm = new Swarm("swarm.py", "1 4 40 8000");
        var client = new Client("recheck");
        client.Add(swarm.Torrent("t1"));
        Check(Wait(30, () => client.Finished.Count == 1), "finished");
        string id = client.Finished[0], file = Path.Combine(client.Downloads, client[id]!.Name);
        using (var f = new FileStream(file, FileMode.Open, FileAccess.Write, FileShare.ReadWrite))
        {
            f.Position = 5 << 20;
            f.Write(new byte[3 << 20], 0, 3 << 20);
        }
        client.Engine.ForceRecheck(new[] { id });
        Check(Wait(10, () => client[id]!.State == StateCode.Downloading), "the damage is found and downloaded again");
        double start = Clock.Now;
        Check(Wait(20, () => client[id]!.State == StateCode.Seeding), $"repaired after {Clock.Now - start:0.0} s");
        client.Engine.SetPaused(new[] { id }, true);
        Check(Wait(3, () => client[id]!.State == StateCode.Finished), "paused and finished");
        Wait(2);
        client.Engine.ForceRecheck(new[] { id });
        Wait(5);
        Check(client[id]!.State == StateCode.Finished && client[id]!.Progress == 100, $"a paused torrent is checked and stays paused: {client[id]!.State}");
        Check(client.Finished.Count == 1, "never reported again");
        client.Stop();
        /* The file is gone */
        File.Delete(file);
        var again = new Client("recheck");
        Check(Wait(10, () => again[id]?.Error != null), $"a missing file is reported: {again[id]?.Error}");
        again.Stop();
    }

    /* Speed */

    private static void TestUploadLimit()
    {
        using var swarm = new Swarm("swarm.py", "1 20 600 12000 take");
        var client = new Client("overhead", settings: s => s.MaxUploadSpeed = 25_000);
        client.Add(swarm.Torrent("t1"));
        Wait(24);
        var speeds = new List<long>();
        double Taken() => double.Parse(Regex.Match(swarm.Stats, @"taken ([\d.]+)").Groups[1].Value, System.Globalization.CultureInfo.InvariantCulture);
        double before = Taken();
        for (int i = 0; i < 16; i++) { Wait(1); speeds.Add(client.List[0].DownloadSpeed / 1000); }
        Console.WriteLine("         " + string.Join(" ", speeds));
        Check(speeds.Skip(8).Average() > 9000, "a low upload limit doesn't slow the download down");
        double rate = (Taken() - before) * 1000 / 16;
        Check(rate is < 32 and > 5, $"upload {rate:0} kB/s with a limit of 25");
        client.Stop();
    }

    private static void TestMixedSwarm()
    {
        using var swarm = new Swarm("utp_swarm.py", "");
        var client = new Client("mixed", settings: s => s.MaxUploadSpeed = 25_000);
        client.Add(swarm.Torrent("t"));
        var speeds = new List<long>();
        for (int i = 0; i < 40; i++) { Wait(1); speeds.Add((client.List.FirstOrDefault()?.DownloadSpeed ?? 0) / 1000); }
        Console.WriteLine("         " + string.Join(" ", speeds));
        Check(speeds.Skip(30).Average() > 2000, "slow uTP peers don't slow the fast ones down");
        client.Stop();
    }
}
