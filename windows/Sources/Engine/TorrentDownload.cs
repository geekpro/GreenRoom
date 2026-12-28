using System;
using System.Collections.Generic;
using System.Linq;

namespace GreenRoom.Engine;

/// One torrent. Everything that changes something runs on the thread of the rules. What only reads
/// can be called from any thread except the window's, because it waits for the engine.
internal sealed class TorrentDownload
{
    /// Resume data isn't saved more often than this, unless something important happened
    private const double SaveInterval = 10;
    private const int MaxKnownPeers = 100;
    private const double MaxRatio = 9999;

    public string Id { get; }
    public GRTorrent Handle { get; }
    private readonly TorrentSession session;
    private Store Store => session.Store;

    private double lastSave = double.NegativeInfinity;
    private int savesInProgress;
    private bool isMoving;
    private readonly List<(string Ip, int Port)> knownPeers = new();
    private bool resumeDataRejected, recheckAsked, wasFinished;
    public bool HasMissingFiles { get; private set; }
    private volatile bool firstLast;
    private (Dictionary<string, string> Files, string Folder)? filesToDelete;
    private List<Action<byte[]?>> torrentFileRequests = new();
    /// Reading these from the engine waits, and they rarely change
    private volatile GRInfo? cachedInfo;
    private volatile FilePriority[]? cachedPriorities;

    /// Something that must be complete before the app ends
    public bool IsBusy => savesInProgress > 0 || isMoving;

    public TorrentDownload(TorrentSession session, GRTorrent handle, string id)
    {
        this.session = session;
        Handle = handle;
        Id = id;
        if (Store[id] is { FirstLastPiecePriority: true })
        {
            firstLast = true;
            ApplyFirstLastPiecePriority(true);
        }
        /* After it was added */
        if (handle.NeedsSaveResumeData) SaveResumeData(true);
    }

    private void Notify(EngineEventType type, bool success = true) => session.Notify(new EngineEvent(type, Id, success));

    /* Events */

    public void Receive(GREvent e)
    {
        switch (e.Type)
        {
            case GREventType.StateChanged:
                HandleStateChanged(e.State);
                Notify(EngineEventType.StateChanged);
                break;
            case GREventType.Finished:
                HasMissingFiles = false;
                Notify(EngineEventType.Finished);
                SaveResumeData(true);
                break;
            case GREventType.Paused:
                Notify(EngineEventType.Paused);
                break;
            case GREventType.Resumed:
                Store.Update(Id, t => t.Error = null);
                Notify(EngineEventType.Resumed);
                break;
            case GREventType.ResumeData:
                if (e.ResumeData != null) Write(e.ResumeData); else savesInProgress = Math.Max(0, savesInProgress - 1);
                break;
            case GREventType.ResumeDataFailed:
                savesInProgress = Math.Max(0, savesInProgress - 1);
                AnswerTorrentFileRequests(null);
                session.CheckStopped();
                break;
            case GREventType.StorageMoved or GREventType.StorageMoveFailed:
                HandleMoved(e.Type == GREventType.StorageMoved);
                break;
            case GREventType.PieceFinished:
                SaveResumeData(false);
                break;
            case GREventType.MetadataReceived:
                cachedPriorities = null;
                HandleMetadata();
                /* If it was chosen when there was no metadata yet */
                if (firstLast) ApplyFirstLastPiecePriority(true);
                SaveResumeData(true);
                break;
            case GREventType.Checked:
                HandleChecked();
                break;
            case GREventType.TorrentError or GREventType.MetadataFailed or GREventType.FileError or GREventType.ResumeRejected:
                HandleError(e);
                break;
        }
    }

    /// A finished torrent has something to download again: a file was damaged,
    /// or one that was skipped is wanted now. Its peers are gone by then
    private void HandleStateChanged(GRState state)
    {
        if (state is GRState.Finished or GRState.Seeding) wasFinished = true;
        else if (state == GRState.Downloading && wasFinished)
        {
            wasFinished = false;
            if (!Handle.Status().IsFinished) Reconnect();
        }
    }

    private void HandleChecked()
    {
        bool asked = recheckAsked;
        recheckAsked = false;
        if (asked || (resumeDataRejected && !HasMissingFiles)) SaveResumeData(true);
        /* The engine hung up on all peers for the check and would wait a minute to call them again */
        if (asked) Reconnect();
    }

    private void HandleError(GREvent e)
    {
        string file = e.FileName.Substring(e.FileName.LastIndexOfAny(new[] { '\\', '/' }) + 1);
        string? message = null;
        bool isNonCritical = false;
        if (e.Type == GREventType.ResumeRejected)
        {
            resumeDataRejected = true;
            if (e.IsFileSizeMismatch) HasMissingFiles = true;
        }
        if (e.ErrorCode != 0)
        {
            string text = SessionErrors.Message(e);
            switch (e.Type)
            {
                case GREventType.TorrentError:
                    message = file == "" ? text : $"[{file}] {text}";
                    isNonCritical = SessionErrors.IsNonCritical(e);
                    break;
                case GREventType.FileError:
                    message = $"[{e.Operation}][{file}] {text}";
                    isNonCritical = SessionErrors.IsNonCritical(e);
                    break;
                case GREventType.ResumeRejected:
                    message = e.IsFileSizeMismatch ? "file sizes mismatch" : $"fast resume data was rejected, reason: {text}";
                    break;
                default:
                    message = text;
                    break;
            }
        }
        if (message != null)
        {
            Log.Error($"Torrent {Id}: {message}");
            if (isNonCritical) { Resume(); return; }
            Store.Update(Id, t => t.Error = message);
            Pause();
        }
        Notify(EngineEventType.Failed);
    }

    private void HandleMetadata()
    {
        if (Info is not { } info || Store[Id] is not { } torrent) return;
        /* Only if it still has no name of its own */
        bool needsName = torrent.Name == "" || torrent.Name.ToLowerInvariant() == Id;
        bool noSpace = Files.FreeSpace(torrent.DownloadPath) is { } free && free < info.TotalSize;
        if (noSpace) Pause();
        Store.Update(Id, t =>
        {
            t.Magnet = null;
            if (needsName) t.Name = info.Name;
            if (noSpace) t.Error = "Not enough free space";
        });
        /* Magnets skip the queue until it is known what to download */
        if (!noSpace && Store[Id]?.ManuallyPaused == false) Handle.SetFlags(GRFlags.AutoManaged);
        Notify(EngineEventType.MetadataLoaded, !noSpace);
        if (noSpace) Notify(EngineEventType.Failed);
    }

    /// The engine has let go of it
    public void HandleRemoved()
    {
        if (filesToDelete is { } d) Store.Writer.Async(() => DownloadedFiles.Delete(d.Files, d.Folder));
        AnswerTorrentFileRequests(null);
        savesInProgress = 0;
        isMoving = false;
    }

    /* Saving */

    public void SaveResumeData(bool force)
    {
        double time = Clock.Now;
        if ((!force && time - lastSave < SaveInterval) || !Handle.IsValid) return;
        lastSave = time;
        savesInProgress++;
        Handle.SaveResumeData();
    }

    private void Write(GRResumeData data)
    {
        var requests = torrentFileRequests;
        torrentFileRequests = new();
        Store.Writer.Async(() =>
        {
            try
            {
                using (data)
                {
                    if (data.Data() is { } bytes) Store.WriteResumeData(Id, bytes);
                    if (requests.Count > 0)
                    {
                        var file = data.TorrentFile();
                        foreach (var request in requests) request(file);
                    }
                }
            }
            finally
            {
                session.Queue.Async(() =>
                {
                    savesInProgress = Math.Max(0, savesInProgress - 1);
                    session.CheckStopped();
                });
            }
        });
    }

    /// The .torrent file, also for what came from a magnet link. Null without metadata.
    /// The answer comes on the writer's thread
    public void GetTorrentFile(Action<byte[]?> answer)
    {
        if (!HasMetadata || !Handle.IsValid) { answer(null); return; }
        torrentFileRequests.Add(answer);
        SaveResumeData(true);
    }

    private void AnswerTorrentFileRequests(byte[]? data)
    {
        var requests = torrentFileRequests;
        torrentFileRequests = new();
        foreach (var request in requests) request(data);
    }

    /* Pause and resume */

    public void Pause()
    {
        Handle.UnsetFlags(GRFlags.AutoManaged | GRFlags.StopWhenReady);
        Handle.Pause();
        SaveResumeData(true);
    }

    /// Not if the user has paused it
    public void Resume()
    {
        if (Store[Id]?.ManuallyPaused == false) DoResume();
    }

    public void PauseManually()
    {
        if (Store.Update(Id, t => t.ManuallyPaused = true)) Pause();
    }

    public void ResumeManually()
    {
        if (Store.Update(Id, t => t.ManuallyPaused = false)) DoResume();
    }

    private void DoResume()
    {
        session.FastReconnect.Start();
        Handle.UnsetFlags(GRFlags.StopWhenReady);
        Handle.SetFlags(GRFlags.AutoManaged);
        Handle.Resume();
        SaveResumeData(true);
    }

    /* Peers */

    public void RequestTrackerAnnounce()
    {
        /* Trackers with a minimum announce interval are asked as soon as it allows */
        /* One by one: the engine ignores the request for all trackers at once */
        int count = Handle.Trackers().Length;
        for (int i = 0; i < count; i++) Handle.Announce(i);
        Handle.AnnounceToDht();
    }

    public void RememberPeers()
    {
        foreach (var peer in Handle.Peers().Take(MaxKnownPeers))
        {
            /* The port of an incoming connection isn't the one to connect to */
            if (peer.IsOutgoing && !knownPeers.Contains((peer.Ip, peer.Port))) knownPeers.Add((peer.Ip, peer.Port));
        }
        /* Forget the oldest ones */
        if (knownPeers.Count > MaxKnownPeers) knownPeers.RemoveRange(0, knownPeers.Count - MaxKnownPeers);
    }

    public void Reconnect()
    {
        if (!Handle.IsValid || Handle.Flags.HasFlag(GRFlags.Paused)) return;
        session.FastReconnect.Start();
        foreach (var (ip, port) in knownPeers)
        {
            /*
             * The engine gives up on a peer after 3 failed attempts, for example while Wi-Fi was off.
             * Each time a tracker names the peer, one failure is forgiven, so name it 3 times.
             */
            for (int i = 0; i < 3; i++) Handle.ConnectPeer(ip, port);
        }
        var status = Handle.Status();
        if (status.HasMetadata && status.NumPeers == 0 && status.ConnectCandidates == 0 && status.ListPeers > 0)
        {
            /*
             * After a torrent was finished, the engine takes all known peers for useless,
             * even if there is something to download again. It only looks at them again when a new
             * one is added. So add one that leads nowhere: this PC, on an unused port
             * (it refuses ports below 1024, and the app itself listens on 10000 or higher)
             */
            Handle.ConnectPeer("127.0.0.1", 9999);
        }
        RequestTrackerAnnounce();
    }

    /// Ends all connections and makes new ones
    public void RenewConnections()
    {
        var flags = Handle.Flags;
        if (flags.HasFlag(GRFlags.Paused) || Handle.Status().State == GRState.CheckingFiles) return;
        RememberPeers();
        bool managed = flags.HasFlag(GRFlags.AutoManaged);
        /* Otherwise the queue could start another torrent in between */
        Handle.UnsetFlags(GRFlags.AutoManaged);
        Handle.Pause();
        Handle.Resume();
        if (managed) Handle.SetFlags(GRFlags.AutoManaged);
        Reconnect();
    }

    public void ForceRecheck()
    {
        HasMissingFiles = false;
        var flags = Handle.Flags;
        int position = Handle.QueuePosition;
        RememberPeers();
        recheckAsked = true;
        Handle.ForceRecheck();
        /* The engine puts it to the end of the queue */
        if (position >= 0) Handle.QueuePosition = position;
        if (flags.HasFlag(GRFlags.Paused) && !flags.HasFlag(GRFlags.AutoManaged))
        {
            /*
             * A paused torrent is never checked, it would show "Checking" forever. So let the engine
             * check it as usual and pause it again by itself as soon as it is done
             */
            Handle.SetFlags(GRFlags.StopWhenReady | GRFlags.AutoManaged);
        }
    }

    /* Trackers */

    public void AddTrackers(IEnumerable<(string Url, int Tier)> trackers, string[] webSeeds)
    {
        foreach (var (url, tier) in trackers) Handle.AddTracker(url, tier);
        foreach (string seed in webSeeds) Handle.AddWebSeed(seed);
        SaveResumeData(true);
    }

    public void DeleteTrackers(HashSet<string> urls)
    {
        Handle.ReplaceTrackers(Handle.Trackers().Select(t => t.Url).Where(u => !urls.Contains(u)));
        SaveResumeData(true);
    }

    /* Files */

    public GRInfo? Info => cachedInfo ??= Handle.IsValid ? Handle.Info() : null;

    public bool HasMetadata => Info != null;

    /// The engine knows more steps than the four that are shown
    private static FilePriority Shown(long p) =>
        p <= 0 ? FilePriority.Ignore : p <= 3 ? FilePriority.Low : p == 4 ? FilePriority.Normal : FilePriority.High;

    public FilePriority[] FilePriorities
    {
        get
        {
            if (cachedPriorities is { } known) return known;
            var read = Handle.FilePriorities().Select(Shown).ToArray();
            if (read.Length > 0) cachedPriorities = read;
            return read;
        }
    }

    /// The key is the number of the file
    public void SetFilePriorities(Dictionary<int, FilePriority> changes)
    {
        if (Info is not { } info) return;
        var all = FilePriorities.ToList();
        while (all.Count < info.Files.Length) all.Add(FilePriority.Normal);
        foreach (var change in changes) if (change.Key >= 0 && change.Key < all.Count) all[change.Key] = change.Value;
        Handle.SetFilePriorities(all.Select(p => (byte)p).ToArray());
        cachedPriorities = all.ToArray();
        if (firstLast) ApplyFirstLastPiecePriority(true);
        SaveResumeData(true);
    }

    public void SetSequentialDownload(bool enabled)
    {
        if (enabled) Handle.SetFlags(GRFlags.Sequential); else Handle.UnsetFlags(GRFlags.Sequential);
        Store.Update(Id, t => t.SequentialDownload = enabled);
        SaveResumeData(true);
    }

    public void SetFirstLastPiecePriority(bool enabled)
    {
        if (firstLast == enabled) return;
        firstLast = enabled;
        Store.Update(Id, t => t.FirstLastPiecePriority = enabled);
        if (!HasMetadata) return;
        ApplyFirstLastPiecePriority(enabled);
        SaveResumeData(true);
    }

    /// Downloads the first and last pieces of every file first
    private void ApplyFirstLastPiecePriority(bool enabled)
    {
        if (Info is not { } info) return;
        var priorities = FilePriorities;
        /*
         * The engine takes over new file priorities a little later. Reading the pieces right after that
         * could give the old ones, so they are made from the files here
         */
        var pieces = new byte[info.NumPieces];
        int count = Math.Min(info.Files.Length, priorities.Length);
        for (int f = 0; f < count; f++)
        {
            if (Pieces(info.Files[f], info) is not { } range) continue;
            for (int i = range.First; i <= range.Last && i < pieces.Length; i++) pieces[i] = Math.Max(pieces[i], (byte)priorities[f]);
        }
        for (int f = 0; enabled && f < count; f++)
        {
            var file = info.Files[f];
            if (priorities[f] == FilePriority.Ignore || file.IsPad || Pieces(file, info) is not { } range) continue;
            /* The index of an AVI file at its end needs up to 1 % of the size */
            int edge = (int)Math.Ceiling(file.Size * 0.01 / info.PieceLength);
            for (int i = 0; i < edge; i++)
                foreach (int piece in new[] { range.First + i, range.Last - i })
                    if (piece >= 0 && piece < pieces.Length) pieces[piece] = (byte)FilePriority.High;
        }
        Handle.SetPiecePriorities(pieces);
    }

    private static (int First, int Last)? Pieces(GRFile file, GRInfo info) =>
        file.Size <= 0 || info.PieceLength <= 0 ? null
            : ((int)(file.Offset / info.PieceLength), (int)((file.Offset + file.Size - 1) / info.PieceLength));

    public void SetDownloadPath(string path)
    {
        if (!Store.Update(Id, t => t.DownloadPath = path)) return;
        isMoving = true;
        Notify(EngineEventType.Moving);
        Handle.MoveStorage(path);
    }

    private void HandleMoved(bool success)
    {
        isMoving = false;
        if (!success)
        {
            /* The files are still where they were */
            string path = Handle.SavePath;
            if (path != "") Store.Update(Id, t => t.DownloadPath = path);
        }
        Notify(EngineEventType.Moved, success);
        SaveResumeData(true);
        session.CheckStopped();
    }

    public Dictionary<string, string> FileList() =>
        Info is { } info && Handle.IsValid
            ? DownloadedFiles.List(info.Files.Where(f => !f.IsPad).Select(f => f.Path), Handle.SavePath) : new();

    /// Only the given files are deleted. If there are none given, none
    public void Remove(Dictionary<string, string>? files = null)
    {
        if (files != null) filesToDelete = (files, Handle.SavePath);
        Store.Delete(Id);
        session.Remove(Handle, false);
    }

    public void RemoveWithAllFiles()
    {
        Store.Delete(Id);
        session.Remove(Handle, true);
    }

    /* Numbers for the details */

    public AdvancedTorrentInfo AdvancedInfo()
    {
        var s = Handle.Status();
        var pieces = Handle.PieceAvailability();
        var result = new AdvancedTorrentInfo
        {
            TotalSeeds = s.NumComplete > 0 ? s.NumComplete : s.ListSeeds,
            Seeds = s.NumSeeds,
            TotalLeechers = s.NumIncomplete > 0 ? s.NumIncomplete : s.ListPeers - s.ListSeeds,
            Leechers = s.NumPeers - s.NumSeeds,
            DownloadedPieces = s.NumPieces,
            ShareRatio = ShareRatio(s),
            ActiveTime = s.ActiveSeconds,
            SeedingTime = s.SeedingSeconds,
            Availability = Availability(pieces)
        };
        if (Info is { } info)
        {
            result.FilesReceivedBytes = Handle.FileProgress();
            result.FilesAvailability = info.Files.Select(file =>
            {
                if (pieces.Length == 0) return -1;
                if (Pieces(file, info) is not { } range || range.Last >= pieces.Length) return 1;
                int there = 0;
                for (int i = range.First; i <= range.Last; i++) if (pieces[i] > 0) there++;
                return (double)there / (range.Last - range.First + 1);
            }).ToArray();
        }
        return result;
    }

    private static double ShareRatio(GRStatus s)
    {
        /*
         * Special case for a seeder who lost its stats,
         * also assume nobody will import a 99% done torrent
         */
        long downloaded = s.AllTimeDownload < s.TotalDone * 0.01 ? s.TotalDone : s.AllTimeDownload;
        if (downloaded == 0) return s.AllTimeUpload == 0 ? 0 : MaxRatio;
        return Math.Min((double)s.AllTimeUpload / downloaded, MaxRatio);
    }

    public static double Availability(long[] pieces)
    {
        if (pieces.Length == 0) return 0;
        long least = pieces.Min();
        return (double)pieces.Count(p => p > 0 && p > least) / pieces.Length + least;
    }

    public TrackerInfo[] Trackers() => Handle.Trackers().Select(t => new TrackerInfo(t)).ToArray();

    public PeerInfo[] Peers() => Handle.Peers().Select(p => new PeerInfo(p)).ToArray();
}
