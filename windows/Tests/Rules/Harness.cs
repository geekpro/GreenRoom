using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using GreenRoom.Engine;

internal static partial class Tests
{
    private static int failures;
    private static readonly ConcurrentQueue<Action> Main_ = new();
    private static readonly int Pid = Process.GetCurrentProcess().Id;
    private static readonly string Root = Path.Combine(Path.GetTempPath(), $"GreenRoomTests-{Pid}");

    private static void Check(bool ok, string what)
    {
        Console.WriteLine((ok ? "    ok   " : "    FAIL ") + what);
        if (!ok) failures++;
    }

    /// Keeps the main thread going, because the engine answers there
    private static bool Wait(double seconds, Func<bool>? condition = null)
    {
        double end = Clock.Now + seconds;
        while (Clock.Now < end)
        {
            while (Main_.TryDequeue(out var action)) action();
            if (condition?.Invoke() == true) return true;
            Thread.Sleep(10);
        }
        return condition?.Invoke() == true;
    }

    private static byte[]? Fetch(string url)
    {
        try { using var web = new WebClient(); return web.DownloadData(url); } catch (WebException) { return null; }
    }

    private sealed class Swarm : IDisposable
    {
        private readonly Process process;
        public string Base { get; }
        /// The same ports again, to come back after a stop
        public int Port { get; }

        public Swarm(string script, string arguments, int port = 0, string? multi = null)
        {
            /* Every test has its own, so that they can run at the same time */
            Port = port != 0 ? port : 20000 + Pid / 4 % 500 * 50;
            Base = $"http://127.0.0.1:{Port}";
            string folder = Environment.GetEnvironmentVariable("SWARMS") ?? throw new Exception("SWARMS isn't set");
            var start = new ProcessStartInfo(Environment.GetEnvironmentVariable("PYTHON") ?? "python", $"\"{Path.Combine(folder, script)}\" {arguments}")
            { UseShellExecute = false, CreateNoWindow = true };
            start.EnvironmentVariables["HTTP"] = $"{Port}";
            start.EnvironmentVariables["BASE"] = $"{Port + 1}";
            if (multi != null) start.EnvironmentVariables["MULTI"] = multi;
            process = Process.Start(start)!;
            if (!Wait(40, () => Fetch(Base + "/stats") != null)) Check(false, "the test swarm started");
        }

        public byte[] Torrent(string name) => Fetch($"{Base}/{name}.torrent")!;
        public string Stats => Encoding.UTF8.GetString(Fetch(Base + "/stats") ?? new byte[0]);

        public void Dispose()
        {
            if (process.HasExited) return;
            process.Kill();
            process.WaitForExit();
        }
    }

    /// The engine with a folder of its own, and without any contact to the outside
    private sealed class Client
    {
        public readonly string Folder, Downloads;
        public readonly TorrentEngine Engine;
        public TorrentInfo[] List = new TorrentInfo[0];
        public readonly List<string> Finished = new();
        public readonly List<EngineEvent> Events = new();
        public int Completed;

        public Client(string name, double minute = 60, Dictionary<string, object>? overrides = null, Action<Settings>? settings = null)
        {
            Folder = Path.Combine(Root, name);
            Downloads = Path.Combine(Folder, "downloads");
            Directory.CreateDirectory(Downloads);
            Directory.CreateDirectory(Path.Combine(Folder, "torrents"));
            var places = new Places(Path.Combine(Folder, "home"));
            /* Written before the engine reads them */
            var s = new Settings(Path.Combine(places.Home, "settings.json"))
            { DownloadFolder = Downloads, TorrentFilesFolder = Path.Combine(Folder, "torrents"), RefreshInterval = 250, MaxUploadSpeed = 0 };
            settings?.Invoke(s);
            var values = new Dictionary<string, object>
            {
                ["allow_multiple_connections_per_ip"] = true, ["enable_dht"] = false, ["enable_lsd"] = false,
                ["enable_upnp"] = false, ["enable_natpmp"] = false, ["listen_interfaces"] = $"127.0.0.1:{SessionSettings.RandomPort()}"
            };
            foreach (var o in overrides ?? new()) values[o.Key] = o.Value;
            Engine = new TorrentEngine(places, Main_.Enqueue, values, true, minute)
            {
                OnFinished = t => Finished.Add(t.Id), OnEvent = Events.Add, OnAllCompleted = () => Completed++
            };
            Engine.OnList = l => List = l;
            Engine.Start();
        }

        public TorrentInfo? this[string id] => List.FirstOrDefault(t => t.Id == id);

        private static AddResult Answer(Action<Action<AddResult>> ask)
        {
            AddResult? result = null;
            ask(r => result = r);
            Wait(10, () => result != null);
            return result ?? throw new Exception("No answer");
        }

        public AddResult Add(byte[] data, string? folder = null) => Answer(a => Engine.AddTorrentFile(data, folder, a));
        public AddResult Add(string file, string? folder = null) => Answer(a => Engine.AddTorrentFile(file, folder, a));
        public AddResult Magnet(string uri) => Answer(a => Engine.AddMagnet(uri, a));

        public double Stop()
        {
            double start = Clock.Now;
            bool done = false;
            Engine.Stop(() => Volatile.Write(ref done, true));
            if (!Wait(40, () => Volatile.Read(ref done))) Check(false, "the engine stopped");
            return Clock.Now - start;
        }

        public bool Exists(string path) => File.Exists(Path.Combine(Downloads, path));
    }

    /// Reading waits for the engine, which must not happen on the main thread
    private static T Background<T>(Func<T> action)
    {
        var task = Task.Run(action);
        Wait(20, () => task.IsCompleted);
        return task.Result;
    }

    private static void MakeFile(string path, int megabytes)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var data = new byte[megabytes << 20];
        new Random(7).NextBytes(data);
        File.WriteAllBytes(path, data);
    }
}
