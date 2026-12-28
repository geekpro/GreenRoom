using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

namespace GreenRoom.Engine;

public static class App
{
    public const string Name = "GreenRoom";
    public const string Version = "1.1.1";
    /// Larger files were chosen by mistake, for example a movie
    public const int MaxTorrentFileSize = 16 * 1024 * 1024;
}

public static class Clock
{
    [DllImport("kernel32.dll")] private static extern ulong GetTickCount64();
    /// Seconds. Also goes on while the PC sleeps
    public static double Now => GetTickCount64() / 1000.0;
}

public static class Log
{
    /// For the tests, which want to see it at once
    public static bool ToConsole;
    public static void Info(string text) => Write("·", text);
    public static void Error(string text) => Write("!", text);
    private static void Write(string mark, string text)
    {
        Trace.WriteLine($"GreenRoom {mark} {text}");
        if (ToConsole) Console.WriteLine($"  {mark} {text}");
    }
}

/// A thread that does one thing after the other. What is given to it can also wait for its time
public sealed class SerialQueue
{
    public sealed class Item
    {
        internal double Due;
        internal long Number;
        internal Action Action = () => { };
        internal volatile bool Cancelled;
        public void Cancel() => Cancelled = true;
    }

    private readonly object gate = new();
    /// Sorted by time, then by the order in which they came
    private readonly List<Item> items = new();
    private readonly Thread thread;
    private long count;

    public SerialQueue(string name, ThreadPriority priority = ThreadPriority.Normal)
    {
        thread = new Thread(Run) { Name = name, IsBackground = true, Priority = priority };
        thread.Start();
    }

    public Item Async(Action action) => After(0, action);

    public Item After(double seconds, Action action)
    {
        lock (gate)
        {
            var item = new Item { Due = seconds <= 0 ? 0 : Clock.Now + seconds, Number = count++, Action = action };
            int i = items.Count;
            while (i > 0 && items[i - 1].Due > item.Due) i--;
            items.Insert(i, item);
            Monitor.Pulse(gate);
            return item;
        }
    }

    /// Again and again until it is cancelled
    public Item Every(double seconds, Action action)
    {
        var handle = new Item();
        void Next() => After(seconds, () =>
        {
            if (handle.Cancelled) return;
            action();
            Next();
        });
        Next();
        return handle;
    }

    /// Waits until everything that was given before is done
    public void Sync()
    {
        if (Thread.CurrentThread == thread) return;
        using var done = new ManualResetEventSlim();
        Async(done.Set);
        done.Wait();
    }

    private void Run()
    {
        while (true)
        {
            Item item;
            lock (gate)
            {
                while (true)
                {
                    if (items.Count == 0) { Monitor.Wait(gate); continue; }
                    double wait = items[0].Due - Clock.Now;
                    if (items[0].Due == 0 || wait <= 0) break;
                    Monitor.Wait(gate, (int)Math.Min(wait * 1000 + 1, 60_000));
                }
                item = items[0];
                items.RemoveAt(0);
            }
            if (item.Cancelled) continue;
            /* One failed step must not end the whole app */
            try { item.Action(); } catch (Exception e) { Log.Error($"{thread.Name}: {e}"); }
        }
    }
}

/// Where everything is kept. The tests use a folder of their own
public sealed class Places
{
    public string Home { get; }
    public Places(string home)
    {
        Home = home;
        Directory.CreateDirectory(ResumeFolder);
    }

    public static Places Standard =>
        new(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), App.Name));

    internal string Torrents => Path.Combine(Home, "torrents.json");
    internal string Settings => Path.Combine(Home, "settings.json");
    internal string EngineState => Path.Combine(Home, "engine.state");
    internal string ResumeFolder => Path.Combine(Home, "resume");
    internal string Resume(string id) => Path.Combine(ResumeFolder, id + ".resume");
}

public static class Files
{
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool MoveFileEx(string from, string to, int flags);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool GetDiskFreeSpaceEx(string folder, out ulong free, out ulong total, out ulong allFree);

    /// Written completely under another name first and then swapped in, so a crash never leaves half a file
    public static void WriteAtomically(string path, byte[] data)
    {
        string temporary = path + ".new";
        using (var file = new FileStream(temporary, FileMode.Create, FileAccess.Write))
        {
            file.Write(data, 0, data.Length);
            file.Flush(true);
        }
        /* A virus scanner can hold a file for a moment */
        for (int attempt = 0; !MoveFileEx(temporary, path, 1 /* replace */); attempt++)
        {
            int error = Marshal.GetLastWin32Error();
            if (attempt == 20)
            {
                try { File.Delete(temporary); } catch (Exception) { }
                throw new IOException(new System.ComponentModel.Win32Exception(error).Message);
            }
            Thread.Sleep(25);
        }
    }

    public static byte[]? TryRead(string path)
    {
        try { return File.ReadAllBytes(path); } catch (Exception) { return null; }
    }

    /// The folder doesn't have to exist yet, its drive does. Waits for the disk
    public static long? FreeSpace(string folder)
    {
        for (string? f = folder; !string.IsNullOrEmpty(f); f = Path.GetDirectoryName(f))
            if (GetDiskFreeSpaceEx(f!.EndsWith("\\") ? f : f + "\\", out ulong free, out _, out _)) return (long)Math.Min(free, long.MaxValue);
        return null;
    }

    /// Paths can be longer than Windows allows without this
    public static string Long(string path) =>
        path.StartsWith(@"\\?\") ? path : path.StartsWith(@"\\") ? @"\\?\UNC\" + path.Substring(2) : @"\\?\" + path.Replace('/', '\\');
}
