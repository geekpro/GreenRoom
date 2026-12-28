using System;
using System.IO;
using System.Linq;

namespace GreenRoom.Engine;

/// Makes a .torrent file from a file or a folder
public sealed class TorrentCreator
{
    public enum Kind { Hybrid, V1Only, V2Only }
    public enum Problem { WrongTracker, WrongWebSeed, NotReadable, NotSaved }
    public sealed class Failure : Exception
    {
        public Problem Problem { get; }
        public Failure(Problem problem, string text) : base(text) { Problem = problem; }
    }
    /// KiB, 0 is automatic
    public static readonly int[] PieceSizes = { 0, 16, 32, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768 };

    public string Source = "", Target = "";
    public int PieceSize;
    public Kind Version = Kind.Hybrid;
    public bool IsPrivate;
    public string Comment = "";
    /// One per line
    public string Trackers = "", WebSeeds = "";
    /// Ends of file names, separated by |
    public string SkipFiles = "";

    private static string Addresses(string text, Problem problem) => string.Join("\n", text.Split('\r', '\n')
        .Select(l => l.Trim()).Where(l => l != "").Select(l => Link.TrackerAddress(l) ?? throw new Failure(problem, l)));

    /// Reads all files, so it can take minutes. Progress is in percent, both on any thread
    public void Build(Action<int> progress)
    {
        string trackers = Addresses(Trackers, Problem.WrongTracker), webSeeds = Addresses(WebSeeds, Problem.WrongWebSeed);
        var skipped = SkipFiles.Split('|').Select(s => s.Trim()).Where(s => s != "").ToArray();
        Native.Accept accept = p =>
        {
            string path = Utf8Text(p), name = path.Substring(path.LastIndexOfAny(new[] { '\\', '/' }) + 1);
            /* Windows' own files */
            return name.Equals("Thumbs.db", StringComparison.OrdinalIgnoreCase) || name.Equals("desktop.ini", StringComparison.OrdinalIgnoreCase)
                || skipped.Any(s => name.EndsWith(s, StringComparison.OrdinalIgnoreCase)) ? 0 : 1;
        };
        Native.Progress report = (piece, count) => progress(count > 0 ? (int)(piece * 100L / count) : 0);
        byte[] data;
        try
        {
            data = Block.Check(Native.gr_build(Native.Utf8(Source.TrimEnd('\\', '/')), PieceSize * 1024, (int)Version, IsPrivate ? 1 : 0,
                Native.Utf8(Comment), Native.Utf8($"{App.Name} {App.Version}"), Native.Utf8(trackers), Native.Utf8(webSeeds), accept, report)).Bytes();
        }
        catch (GRException e) { throw new Failure(Problem.NotReadable, e.Message.Trim()); }
        GC.KeepAlive(accept);
        GC.KeepAlive(report);
        try { Files.WriteAtomically(Target, data); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { throw new Failure(Problem.NotSaved, e.Message.Trim()); }
    }

    private static string Utf8Text(IntPtr p)
    {
        int n = 0;
        while (System.Runtime.InteropServices.Marshal.ReadByte(p, n) != 0) n++;
        var bytes = new byte[n];
        System.Runtime.InteropServices.Marshal.Copy(p, bytes, 0, n);
        return System.Text.Encoding.UTF8.GetString(bytes);
    }
}
