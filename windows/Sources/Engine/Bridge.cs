using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;

namespace GreenRoom.Engine;

// The C# side of windows/Bridge/bridge.cpp. The blocks are read in the same order in which they are written there.
//
// "Waits": the call is answered by the engine's network thread. It must never be made on the window's thread.

internal enum GRState { Unknown = 0, CheckingFiles = 1, DownloadingMetadata = 2, Downloading = 3, Finished = 4, Seeding = 5, CheckingResumeData = 7 }

[Flags]
internal enum GRFlags { None = 0, Paused = 1, AutoManaged = 2, Sequential = 4, StopWhenReady = 8 }

internal enum GREventType
{
    TorrentAdded, StateChanged, Finished, Removed, Paused, Resumed, ResumeData, ResumeDataFailed, StorageMoved, StorageMoveFailed,
    PieceFinished, MetadataReceived, MetadataFailed, TorrentError, FileError, ResumeRejected, Checked, Stats, StateUpdate,
    ListenSucceeded, ListenFailed, SessionError, PortMapError
}

internal sealed class GRException : Exception
{
    public GRException(string text) : base(text) { }
}

internal sealed class Block
{
    private static readonly Encoding Strict = new UTF8Encoding(false, true);
    private static readonly Encoding Latin = Encoding.GetEncoding(28591);
    private readonly byte[] data;
    private int at;

    private Block(IntPtr p)
    {
        data = new byte[Marshal.ReadInt32(p)];
        Marshal.Copy(p + 4, data, 0, data.Length);
    }

    /// The engine keeps it
    public static Block Copy(IntPtr p) => new(p);

    /// Null if the engine had nothing to say
    public static Block? Take(IntPtr p)
    {
        if (p == IntPtr.Zero) return null;
        try { return new Block(p); } finally { Native.gr_free(p); }
    }

    /// For the answers that can be an error
    public static Block Check(IntPtr p)
    {
        var block = Take(p) ?? throw new GRException("Out of memory");
        if (block.Flag()) return block;
        block.Int();
        throw new GRException(block.Text());
    }

    public int Int() { int v = BitConverter.ToInt32(data, at); at += 4; return v; }
    public long Long() { long v = BitConverter.ToInt64(data, at); at += 8; return v; }
    public double Double() { double v = BitConverter.ToDouble(data, at); at += 8; return v; }
    public bool Flag() => data[at++] != 0;
    public byte[] Bytes() { int n = Int(); var v = new byte[n]; Buffer.BlockCopy(data, at, v, 0, n); at += n; return v; }

    public string Text()
    {
        int n = Int();
        at += n;
        /* Names in torrents and messages of trackers can contain anything */
        try { return Strict.GetString(data, at - n, n); } catch (DecoderFallbackException) { return Latin.GetString(data, at - n, n); }
    }

    public T[] List<T>(Func<T> read)
    {
        var list = new T[Int()];
        for (int i = 0; i < list.Length; i++) list[i] = read();
        return list;
    }
}

internal sealed class TorrentHandle : SafeHandle
{
    public TorrentHandle() : base(IntPtr.Zero, true) { }
    public TorrentHandle(IntPtr p) : base(p, true) { }
    public override bool IsInvalid => handle == IntPtr.Zero;
    protected override bool ReleaseHandle() { Native.gr_t_free(handle); return true; }
}

internal sealed class ResumeHandle : SafeHandle
{
    public ResumeHandle() : base(IntPtr.Zero, true) { }
    public ResumeHandle(IntPtr p) : base(p, true) { }
    public override bool IsInvalid => handle == IntPtr.Zero;
    protected override bool ReleaseHandle() { Native.gr_resume_free(handle); return true; }
}

internal static class Native
{
    private const string Dll = "GreenRoomEngine.dll";
    private const CallingConvention C = CallingConvention.Cdecl;

    /// As the engine wants its texts
    public static byte[] Utf8(string text) => Encoding.UTF8.GetBytes(text.Replace("\0", "") + "\0");

    [UnmanagedFunctionPointer(CallingConvention.StdCall)] public delegate void Handler(IntPtr block, IntPtr torrent, IntPtr resume);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] public delegate int Accept(IntPtr path);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] public delegate void Progress(int piece, int count);

    [DllImport(Dll, CallingConvention = C)] public static extern void gr_free(IntPtr p);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_info(byte[] data, int size);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_magnet(byte[] uri);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_resume_free(IntPtr p);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_resume_data(ResumeHandle p);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_resume_torrent(ResumeHandle p);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_resume_paths(byte[] data, int size);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_free(IntPtr t);
    [DllImport(Dll, CallingConvention = C)] public static extern int gr_t_valid(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_id(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_status(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_info(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_name(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_save_path(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern int gr_t_flags(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_set_flags(TorrentHandle t, int flags);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_unset_flags(TorrentHandle t, int flags);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_pause(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_resume(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern int gr_t_needs_save(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_save(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_recheck(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern int gr_t_queue(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_set_queue(TorrentHandle t, int position);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_max_connections(TorrentHandle t, int count);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_max_uploads(TorrentHandle t, int count);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_trackers(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_add_tracker(TorrentHandle t, byte[] url, int tier);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_replace_trackers(TorrentHandle t, byte[] urls);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_add_web_seed(TorrentHandle t, byte[] url);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_announce(TorrentHandle t, int index);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_announce_dht(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_peers(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_connect(TorrentHandle t, byte[] ip, int port);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_availability(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_file_progress(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_t_file_priorities(TorrentHandle t);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_set_file_priorities(TorrentHandle t, byte[] list, int count);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_set_piece_priorities(TorrentHandle t, byte[] list, int count);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_t_move(TorrentHandle t, byte[] path);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_version();
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_fingerprint(byte[] letters, int major, int minor, int tiny);
    [DllImport(Dll, CallingConvention = C)] public static extern int gr_known_setting(byte[] name);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_s_new(byte[] settings, byte[] state, int size, Handler handler);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_s_apply(IntPtr s, byte[] settings);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_s_dht_state(IntPtr s);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_s_request_status(IntPtr s);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_s_reopen_sockets(IntPtr s);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_s_limit_local(IntPtr s);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_s_add_torrent(IntPtr s, byte[] data, int size, byte[] id, byte[] path, byte[] files, int count, int flags);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_s_add_magnet(IntPtr s, byte[] uri, byte[] id, byte[] path, int flags);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_s_add_resume(IntPtr s, byte[] data, int size, byte[] id, int flags);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_s_remove(IntPtr s, TorrentHandle t, int deleteFiles);
    [DllImport(Dll, CallingConvention = C)] public static extern void gr_s_stop(IntPtr s, int milliseconds);
    [DllImport(Dll, CallingConvention = C)] public static extern IntPtr gr_build(byte[] path, int pieceSize, int version, int isPrivate, byte[] comment, byte[] creator, byte[] trackers, byte[] webSeeds, Accept accept, Progress progress);
}

internal sealed class GRFile
{
    /// Inside the torrent
    public string Path = "";
    public long Size, Offset;
    /// Filler between files that some torrents contain. It never exists on the disk
    public bool IsPad;
}

/// What a .torrent file contains
internal sealed class GRInfo
{
    public readonly string Name;
    /// The hash that names the torrent in the whole app
    public readonly string HashString;
    /// The same torrent can be known under its older hash too. Empty if it has none
    public readonly string HashV1, HashV2;
    public readonly long TotalSize;
    public readonly int PieceLength, NumPieces;
    public readonly GRFile[] Files;
    public readonly string Comment, Creator;
    /// Seconds since 1970, 0 if unknown
    public readonly long CreationDate;
    public readonly string[] Trackers, WebSeeds;
    public readonly int[] TrackerTiers;

    public GRInfo(Block b)
    {
        Name = b.Text();
        HashString = b.Text();
        HashV1 = b.Text();
        HashV2 = b.Text();
        TotalSize = b.Long();
        PieceLength = b.Int();
        NumPieces = b.Int();
        Files = b.List(() => new GRFile { Path = b.Text(), Size = b.Long(), Offset = b.Long(), IsPad = b.Flag() });
        Comment = b.Text();
        Creator = b.Text();
        CreationDate = b.Long();
        Trackers = b.List(b.Text);
        WebSeeds = b.List(b.Text);
        TrackerTiers = b.List(b.Int);
    }

    /// Throws if it isn't one
    public static GRInfo Read(byte[] data) => new(Block.Check(Native.gr_info(data, data.Length)));
}

internal sealed class GRMagnet
{
    public readonly string HashString, HashV1, Name;
    public readonly string[] Trackers, WebSeeds;

    /// Throws if it isn't one
    public GRMagnet(string uri)
    {
        var b = Block.Check(Native.gr_magnet(Native.Utf8(uri)));
        HashString = b.Text();
        HashV1 = b.Text();
        Name = b.Text();
        Trackers = b.List(b.Text);
        WebSeeds = b.List(b.Text);
    }
}

/// Copy of the engine's numbers for one torrent
internal sealed class GRStatus
{
    public string Id = "";
    public GRState State;
    public GRFlags Flags;
    public bool IsFinished, IsSeeding, HasMetadata;
    public int ProgressPpm;
    public long TotalDone, TotalWanted, TotalWantedDone, TotalPayloadDownload, AllTimeUpload, AllTimeDownload;
    public int DownloadRate, UploadRate, NumPeers, NumSeeds, NumComplete, NumIncomplete, ListPeers, ListSeeds, ConnectCandidates, NumPieces;
    public long ActiveSeconds, SeedingSeconds;

    public GRStatus() { }
    public GRStatus(Block b)
    {
        Id = b.Text();
        State = (GRState)b.Int();
        Flags = (GRFlags)b.Int();
        IsFinished = b.Flag();
        IsSeeding = b.Flag();
        HasMetadata = b.Flag();
        ProgressPpm = b.Int();
        TotalDone = b.Long();
        TotalWanted = b.Long();
        TotalWantedDone = b.Long();
        TotalPayloadDownload = b.Long();
        AllTimeUpload = b.Long();
        AllTimeDownload = b.Long();
        DownloadRate = b.Int();
        UploadRate = b.Int();
        NumPeers = b.Int();
        NumSeeds = b.Int();
        NumComplete = b.Int();
        NumIncomplete = b.Int();
        ListPeers = b.Int();
        ListSeeds = b.Int();
        ConnectCandidates = b.Int();
        NumPieces = b.Int();
        ActiveSeconds = b.Long();
        SeedingSeconds = b.Long();
    }
}

/// How one network interface got along with a tracker
internal sealed class GRAnnounce
{
    public bool Updating;
    public int Fails;
    public string Message = "", LastError = "";
}

internal sealed class GRTracker
{
    public string Url = "";
    public int Tier;
    public bool Verified;
    public GRAnnounce[] Announces = Array.Empty<GRAnnounce>();
}

internal sealed class GRPeer
{
    public string Ip = "", Client = "";
    public int Port, DownSpeed, UpSpeed, ProgressPpm;
    public long TotalDownload, TotalUpload;
    public bool IsUtp, IsWebSeed;
    /// False while the connection is still being made. Only then it is known if it is encrypted
    public bool IsConnected;
    /// Everything that is sent and received. Not a connection of which only the beginning is hidden
    public bool IsEncrypted;
    /// We called the peer, so its port is the one to call again
    public bool IsOutgoing;
    /// Which part of the missing pieces the peer has, 0 to 1
    public double Relevance;
}

/// The state of a torrent, as the engine handed it over. Turning it into bytes is slow, so that
/// happens only when asked for, on the caller's thread
internal sealed class GRResumeData : IDisposable
{
    private readonly ResumeHandle handle;
    public GRResumeData(IntPtr p) { handle = new ResumeHandle(p); }
    public void Dispose() => handle.Dispose();
    public byte[]? Data() => Block.Take(Native.gr_resume_data(handle))?.Bytes();
    /// The .torrent file, or null without metadata
    public byte[]? TorrentFile() => Block.Take(Native.gr_resume_torrent(handle))?.Bytes();
    public static string[] FilePaths(byte[] data)
    {
        var b = Block.Take(Native.gr_resume_paths(data, data.Length));
        return b == null ? Array.Empty<string>() : b.List(b.Text);
    }
}

internal sealed class GRTorrent
{
    internal readonly TorrentHandle Handle;
    public GRTorrent(IntPtr p) { Handle = new TorrentHandle(p); }

    private static string Text(IntPtr p) => Block.Take(p)?.Text() ?? "";
    private static long[] Numbers(IntPtr p) { var b = Block.Take(p); return b == null ? Array.Empty<long>() : b.List(b.Long); }

    public bool IsValid => Native.gr_t_valid(Handle) != 0;
    public GRStatus Status() => Block.Take(Native.gr_t_status(Handle)) is { } b ? new GRStatus(b) : new GRStatus();   // Waits
    public GRInfo? Info() => Block.Take(Native.gr_t_info(Handle)) is { } b ? new GRInfo(b) : null;   // Waits
    public string SavePath => Text(Native.gr_t_save_path(Handle));   // Waits
    public GRFlags Flags => (GRFlags)Native.gr_t_flags(Handle);      // Waits
    public void SetFlags(GRFlags flags) => Native.gr_t_set_flags(Handle, (int)flags);
    public void UnsetFlags(GRFlags flags) => Native.gr_t_unset_flags(Handle, (int)flags);
    public void Pause() => Native.gr_t_pause(Handle);
    public void Resume() => Native.gr_t_resume(Handle);
    public bool NeedsSaveResumeData => Native.gr_t_needs_save(Handle) != 0;   // Waits
    public void SaveResumeData() => Native.gr_t_save(Handle);
    public void ForceRecheck() => Native.gr_t_recheck(Handle);
    /// Reading waits. -1 when finished
    public int QueuePosition { get => Native.gr_t_queue(Handle); set => Native.gr_t_set_queue(Handle, value); }
    public void SetMaxConnections(int count) => Native.gr_t_max_connections(Handle, count);
    public void SetMaxUploads(int count) => Native.gr_t_max_uploads(Handle, count);

    public GRTracker[] Trackers()   // Waits
    {
        if (Block.Take(Native.gr_t_trackers(Handle)) is not { } b) return Array.Empty<GRTracker>();
        return b.List(() => new GRTracker
        {
            Url = b.Text(), Tier = b.Int(), Verified = b.Flag(),
            Announces = b.List(() => new GRAnnounce { Updating = b.Flag(), Fails = b.Int(), Message = b.Text(), LastError = b.Text() })
        });
    }

    public void AddTracker(string url, int tier) => Native.gr_t_add_tracker(Handle, Native.Utf8(url), tier);
    public void ReplaceTrackers(IEnumerable<string> urls) => Native.gr_t_replace_trackers(Handle, Native.Utf8(string.Join("\n", urls)));
    public void AddWebSeed(string url) => Native.gr_t_add_web_seed(Handle, Native.Utf8(url));
    public void Announce(int tracker) => Native.gr_t_announce(Handle, tracker);
    public void AnnounceToDht() => Native.gr_t_announce_dht(Handle);

    public GRPeer[] Peers()   // Waits
    {
        if (Block.Take(Native.gr_t_peers(Handle)) is not { } b) return Array.Empty<GRPeer>();
        return b.List(() => new GRPeer
        {
            Ip = b.Text(), Port = b.Int(), Client = b.Text(), TotalDownload = b.Long(), TotalUpload = b.Long(),
            DownSpeed = b.Int(), UpSpeed = b.Int(), ProgressPpm = b.Int(), IsUtp = b.Flag(), IsWebSeed = b.Flag(),
            IsConnected = b.Flag(), IsEncrypted = b.Flag(), IsOutgoing = b.Flag(), Relevance = b.Double()
        });
    }

    public void ConnectPeer(string ip, int port) => Native.gr_t_connect(Handle, Native.Utf8(ip), port);
    /// How often each piece exists, here and at the connected peers
    public long[] PieceAvailability() => Numbers(Native.gr_t_availability(Handle));   // Waits
    public long[] FileProgress() => Numbers(Native.gr_t_file_progress(Handle));       // Waits
    public long[] FilePriorities() => Numbers(Native.gr_t_file_priorities(Handle));   // Waits
    public void SetFilePriorities(byte[] list) => Native.gr_t_set_file_priorities(Handle, list, list.Length);
    public void SetPiecePriorities(byte[] list) => Native.gr_t_set_piece_priorities(Handle, list, list.Length);
    public void MoveStorage(string path) => Native.gr_t_move(Handle, Native.Utf8(path));
}

internal sealed class GREvent
{
    public readonly GREventType Type;
    /// Empty if it isn't about a torrent
    public readonly string Id;
    public readonly GRState State, PreviousState;
    /// 0 if there is no error
    public readonly int ErrorCode;
    public readonly string ErrorMessage;
    public readonly bool IsFileSizeMismatch;
    public readonly string FileName, Operation;
    public readonly int Port;
    public readonly long SentBytes, SentPayloadBytes, ReceivedBytes, DhtNodes;
    public readonly GRStatus[] Statuses;
    public readonly GRTorrent? Torrent;
    public readonly GRResumeData? ResumeData;

    public GREvent(Block b, GRTorrent? torrent, GRResumeData? resume)
    {
        Type = (GREventType)b.Int();
        Id = b.Text();
        State = (GRState)b.Int();
        PreviousState = (GRState)b.Int();
        ErrorCode = b.Int();
        ErrorMessage = b.Text().Trim();
        IsFileSizeMismatch = b.Flag();
        FileName = b.Text();
        Operation = b.Text();
        Port = b.Int();
        SentBytes = b.Long();
        SentPayloadBytes = b.Long();
        ReceivedBytes = b.Long();
        DhtNodes = b.Long();
        Statuses = b.List(() => new GRStatus(b));
        Torrent = torrent;
        ResumeData = resume;
    }
}

internal sealed class GRSession
{
    private IntPtr session;
    /// The engine calls it, so it must not be collected
    private readonly Native.Handler handler;

    public static string LibraryVersion => Block.Take(Native.gr_version())?.Text() ?? "";
    /// Two letters and the version, as other peers see it
    public static string Fingerprint(string letters, int major, int minor, int tiny) =>
        Block.Take(Native.gr_fingerprint(Native.Utf8(letters), major, minor, tiny))?.Text() ?? "";
    public static bool IsKnownSetting(string name) => Native.gr_known_setting(Native.Utf8(name)) != 0;

    private static byte[] Pack(Dictionary<string, object> settings) => Native.Utf8(string.Join("\n", settings.Select(s =>
        s.Key + "=" + (s.Value is bool b ? b ? "1" : "0" : Convert.ToString(s.Value, CultureInfo.InvariantCulture)))));

    /// The handler is called on the thread that delivers all events, so it must be quick
    public GRSession(Dictionary<string, object> settings, byte[]? dhtState, Action<GREvent> handle)
    {
        handler = (block, torrent, resume) =>
        {
            try
            {
                var t = torrent == IntPtr.Zero ? null : new GRTorrent(torrent);
                var r = resume == IntPtr.Zero ? null : new GRResumeData(resume);
                handle(new GREvent(Block.Copy(block), t, r));
            }
            catch (Exception e) { Log.Error($"Event of the engine: {e}"); }
        };
        session = Native.gr_s_new(Pack(settings), dhtState ?? Array.Empty<byte>(), dhtState?.Length ?? 0, handler);
        if (session == IntPtr.Zero) throw new GRException("The engine didn't start");
    }

    /// Only what is contained changes. Doesn't wait
    public void Apply(Dictionary<string, object> settings) => Native.gr_s_apply(session, Pack(settings));
    public byte[] DhtState() => Block.Take(Native.gr_s_dht_state(session))?.Bytes() ?? Array.Empty<byte>();   // Waits
    public void RequestStatusUpdates() => Native.gr_s_request_status(session);
    public void ReopenNetworkSockets() => Native.gr_s_reopen_sockets(session);
    /// For the tests: peers in the own network count for the speed limits too
    public void LimitLocalPeers() => Native.gr_s_limit_local(session);

    public void AddTorrent(byte[] data, string id, string path, GRFlags flags) => Block.Check(Native.gr_s_add_torrent(
        session, data, data.Length, Native.Utf8(id), Native.Utf8(path), Array.Empty<byte>(), 0, (int)flags));
    public void AddMagnet(string uri, string id, string path, GRFlags flags) =>
        Block.Check(Native.gr_s_add_magnet(session, Native.Utf8(uri), Native.Utf8(id), Native.Utf8(path), (int)flags));
    /// Everything comes from the saved data, except whether it runs
    public void AddResumeData(byte[] data, string id, GRFlags flags) =>
        Block.Check(Native.gr_s_add_resume(session, data, data.Length, Native.Utf8(id), (int)flags));
    public void Remove(GRTorrent torrent, bool deleteFiles) => Native.gr_s_remove(session, torrent.Handle, deleteFiles ? 1 : 0);

    /// Tells the trackers and ends all connections. Waits, at most as long as given.
    /// The few bytes of the session stay until the app ends, so a late call finds nothing instead of crashing
    public void Stop(double seconds) => Native.gr_s_stop(session, (int)(seconds * 1000));
}
