using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;

namespace GreenRoom.Engine;

/// What the window talks to. Nothing here waits for the engine, except the functions whose
/// description says so. Those are for the thread that reads the details of the open torrent.
public sealed class TorrentEngine
{
    private const double PriorityDelay = 0.5; /* s */

    public Settings Settings { get; }
    private readonly Store store;
    private readonly TorrentSession session;
    private readonly StallRecovery stallRecovery;
    private readonly TorrentInfoProvider provider;
    private readonly DownloadsCompletedListener downloadsCompleted;
    private SerialQueue.Item? priorityChange;
    private int started;
    /// One after the other, so that they are listed in the order in which they were chosen
    private readonly SerialQueue files = new("Files");
    /// Runs something on the window's thread
    private readonly Action<Action> main;

    /* All of these are called on the window's thread */
    public Action<TorrentInfo[]> OnList = _ => { };
    public Action<EngineEvent> OnEvent = _ => { };
    /// Finished for the first time
    public Action<Torrent> OnFinished = _ => { };
    public Action OnAllCompleted = () => { };

    public static string LibraryVersion => GRSession.LibraryVersion;

    /// overrides: values for the engine that the tests need.
    /// limitLocalPeers: the engine sets no speed limits in the own network. The tests need them.
    /// minute: shorter in the tests, for the waiting times of the stall recovery
    public TorrentEngine(Places places, Action<Action> main, Dictionary<string, object>? overrides = null,
                         bool limitLocalPeers = false, double minute = 60)
    {
        this.main = main;
        Settings = new Settings(places.Settings);
        store = new Store(places);
        var values = new SessionSettings
        {
            DownloadRateLimit = Settings.MaxDownloadSpeed,
            UploadRateLimit = Settings.MaxUploadSpeed,
            EncryptionRequired = Settings.RequireEncryption,
            Port = Settings.UseRandomPort || Settings.FixedPort <= 0 ? SessionSettings.RandomPort() : Settings.FixedPort
        };
        session = new TorrentSession(store, values, overrides ?? new(), limitLocalPeers);
        stallRecovery = new StallRecovery(session, Settings, minute);
        downloadsCompleted = new DownloadsCompletedListener(session, () =>
        {
            if (!Settings.ShutdownWhenComplete) return;
            Log.Info("All downloads are complete");
            main(() => OnAllCompleted());
        });
        provider = new TorrentInfoProvider(Settings, MakeList, session.RequestTorrentUpdates, list => main(() => OnList(list)));
        store.OnChange = provider.SavedDataChanged;
        session.Observe(Handle);
        Settings.Changed += key => session.Queue.Async(() => HandleSetting(key));
    }

    /* Start and stop */

    public void Start()
    {
        if (Interlocked.Exchange(ref started, 1) == 1) return;
        session.Start();
        session.Queue.Async(stallRecovery.Start);
        provider.Start();
    }

    /// Calls back on any thread when everything is saved and all connections are closed
    public void Stop(Action completion)
    {
        provider.Stop();
        session.Queue.Async(stallRecovery.Stop);
        session.Stop(completion);
    }

    /// The PC has woken up
    public void Wake() => session.Queue.Async(() => stallRecovery.ReconnectSoon("Awake again"));

    /* Events */

    private void Handle(EngineEvent e)
    {
        provider.Handle(e);
        switch (e.Type)
        {
            case EngineEventType.Updated:
                return;
            case EngineEventType.Added:
                ChangePriorities();
                SaveTorrentFile(e.Text);
                break;
            case EngineEventType.Loaded:
                ChangePriorities();
                break;
            case EngineEventType.MetadataLoaded:
                if (e.Success) SaveTorrentFile(e.Text);
                break;
            case EngineEventType.Finished:
                downloadsCompleted.TorrentFinished(e.Text);
                HandleFinished(e.Text);
                break;
        }
        main(() => OnEvent(e));
    }

    private void HandleFinished(string id)
    {
        if (store[id] is not { HasFinished: false } torrent) return;
        store.Update(id, t => t.HasFinished = true);
        main(() => OnFinished(torrent));
        /* The files are kept */
        if (Settings.RemoveWhenSeeding) session.Queue.Async(() => session.DeleteTorrent(id, false));
    }

    private void HandleSetting(Settings.Key key)
    {
        if (!session.IsRunning) return;
        var values = session.CurrentSettings;
        switch (key)
        {
            case Settings.Key.MaxDownloadSpeed: values.DownloadRateLimit = Settings.MaxDownloadSpeed; break;
            case Settings.Key.MaxUploadSpeed: values.UploadRateLimit = Settings.MaxUploadSpeed; break;
            case Settings.Key.RequireEncryption: values.EncryptionRequired = Settings.RequireEncryption; break;
            case Settings.Key.UseRandomPort:
                /* Keep the current port from now on */
                if (!Settings.UseRandomPort) Settings.FixedPort = values.Port;
                return;
            default: return;
        }
        session.SetSettings(values);
    }

    /* The list */

    private TorrentInfo[] MakeList() => store.All.Reverse().Select(torrent =>
    {
        var info = new TorrentInfo
        {
            Id = torrent.Id, Name = torrent.Name, DateAdded = torrent.DateAdded, Error = torrent.Error, Priority = torrent.Priority,
            IsFinished = torrent.HasFinished, SequentialDownload = torrent.SequentialDownload, FirstLastPiecePriority = torrent.FirstLastPiecePriority
        };
        if (session.Task(torrent.Id) == null || session.Snapshot(torrent.Id) is not { } live) return info;
        info.State = live.State;
        info.IsFinished = live.Finished;
        info.Progress = live.Progress;
        info.ReceivedBytes = live.ReceivedBytes;
        info.UploadedBytes = live.SentBytes;
        info.TotalBytes = live.TotalWanted;
        info.DownloadSpeed = live.DownloadSpeed;
        info.UploadSpeed = live.UploadSpeed;
        info.Eta = live.Eta;
        info.TotalPeers = live.TotalPeers;
        info.Peers = live.ConnectedPeers;
        /* The check runs only every few seconds */
        info.Stalled = live.DownloadSpeed == 0 && stallRecovery.IsStalled(torrent.Id);
        info.PeerSearch = stallRecovery.SearchOf(torrent.Id);
        info.WaitingForCheck = live.WaitingForCheck;
        return info;
    }).ToArray();

    /* Adding */

    /// Starts downloading to the chosen folder at once, without any questions.
    /// Answers on the window's thread with the name
    public void AddMagnet(string uri, Action<AddResult> answer) =>
        session.Queue.Async(() => Reply(answer, () => session.AddMagnet(uri, Settings.DownloadFolder)));

    /// The same for the contents of a .torrent file. If the torrent is already in the list, it keeps
    /// its settings and only gets the trackers of the file
    public void AddTorrentFile(byte[] data, string? folder, Action<AddResult> answer) => session.Queue.Async(() => Reply(answer, () =>
        data.Length > App.MaxTorrentFileSize ? throw new AddException(AddProblem.WrongFile)
            : session.AddTorrentFile(data, folder ?? Settings.DownloadFolder)));

    public void AddTorrentFile(string file, string? folder, Action<AddResult> answer) => files.Async(() =>
    {
        try { AddTorrentFile(Read(file), folder, answer); }
        catch (AddException e) { Reply(answer, () => throw e); }
    });

    /// Not a whole movie, if the wrong file was chosen
    private static byte[] Read(string file)
    {
        try
        {
            using var stream = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            if (stream.Length > App.MaxTorrentFileSize) throw new AddException(AddProblem.WrongFile);
            var data = new MemoryStream();
            stream.CopyTo(data);
            return data.ToArray();
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException)
        {
            throw new AddException(Directory.Exists(file) ? AddProblem.WrongFile : AddProblem.MissingFile);
        }
    }

    public void AddWebLink(string link, Action<AddResult> answer) => LinkFetcher.Fetch(link, data =>
    {
        if (data == null) Reply(answer, () => throw new AddException(AddProblem.LinkFailed));
        else AddTorrentFile(data, null, r =>
        {
            if (r.Problem == AddProblem.WrongFile) r.Problem = AddProblem.WrongLink;
            answer(r);
        });
    });

    private void Reply(Action<AddResult> answer, Func<string> action)
    {
        var result = new AddResult();
        try { result.Name = action(); }
        catch (AddException e) { result.Name = e.TorrentName; result.Problem = e.Problem; }
        main(() => answer(result));
    }

    /* Changing */

    public void SetPaused(string[] ids, bool paused) => session.SetPausedManually(ids, paused);

    public void Delete(string[] ids, bool withFiles) =>
        session.Queue.Async(() => { foreach (string id in ids) session.DeleteTorrent(id, withFiles); });

    public void ForceRecheck(string[] ids) =>
        session.Queue.Async(() => { foreach (string id in ids) session.Task(id)?.ForceRecheck(); });

    public void ForceAnnounce(string[] ids) => stallRecovery.SearchPeers(ids);

    /// 1 is high, 0 is normal, -1 is low
    public void SetPriority(string[] ids, int priority) => session.Queue.Async(() =>
    {
        foreach (string id in ids) store.Update(id, t => t.Priority = priority);
        session.Notify(new EngineEvent(EngineEventType.Updated));
        ChangePriorities();
    });

    private void ChangePriorities() => session.Queue.Async(() =>
    {
        priorityChange?.Cancel();
        priorityChange = session.Queue.After(PriorityDelay, session.ApplyPriorities);
    });

    public void SetName(string id, string name) => session.Queue.Async(() => store.Update(id, t => t.Name = name));
    public void SetDownloadFolder(string id, string folder) => Change(id, t => t.SetDownloadPath(folder));
    public void SetSequentialDownload(string id, bool enabled) => Change(id, t => t.SetSequentialDownload(enabled));
    public void SetFirstLastPiecePriority(string id, bool enabled) => Change(id, t => t.SetFirstLastPiecePriority(enabled));
    /// The key is the number of the file
    public void SetFilePriorities(string id, Dictionary<int, FilePriority> changes) => Change(id, t => t.SetFilePriorities(changes));
    public void DeleteTrackers(string id, HashSet<string> urls) => Change(id, t => t.DeleteTrackers(urls));

    private void Change(string id, Action<TorrentDownload> action) =>
        session.Queue.Async(() => { if (session.Task(id) is { } task) action(task); });

    /* Reading */

    public Torrent? Torrent(string id) => store[id];
    public SessionStats SessionStats => session.SessionStats;

    /* These wait for the engine. The answer is null without the torrent, or without metadata */
    public MetaInfo? MetaInfo(string id) => session.Task(id)?.Info is { } info ? new MetaInfo(info) : null;
    public AdvancedTorrentInfo? AdvancedInfo(string id) => session.Task(id)?.AdvancedInfo();
    /// One for each entry, also for the fillers
    public FilePriority[] FilePriorities(string id) => session.Task(id)?.FilePriorities ?? Array.Empty<FilePriority>();
    public TrackerInfo[]? Trackers(string id) => session.Task(id)?.Trackers();
    public PeerInfo[]? Peers(string id) => session.Task(id)?.Peers();

    /* Copies of .torrent files */

    private void SaveTorrentFile(string id) => session.Queue.Async(() =>
    {
        if (session.Task(id) is not { } task || store[id] is not { } torrent) return;
        string folder = Settings.TorrentFilesFolder;
        /* A magnet has nothing to save until its metadata arrives */
        task.GetTorrentFile(data =>
        {
            if (data == null) return;
            try { Save(data, id, torrent.Name, folder); }
            catch (Exception e) { Log.Error($"The .torrent file was not saved: {e.Message}"); }
        });
    });

    private static void Save(byte[] data, string id, string name, string folder)
    {
        string clean = FileName(name), file = Path.Combine(folder, clean + ".torrent");
        if (File.Exists(file))
        {
            string? hash = null;
            try { hash = GRInfo.Read(Read(file)).HashString; } catch (Exception) { }
            if (hash == id) return;
            /* Never replace a saved file of another torrent that has the same name */
            file = Path.Combine(folder, $"{clean} ({id.Substring(0, 8)}).torrent");
        }
        Directory.CreateDirectory(folder);
        Files.WriteAtomically(file, data);
    }

    /// A name can contain anything, but a file name can't
    internal static string FileName(string name)
    {
        string clean = new(name.Select(c => c < 32 || "<>:\"/\\|?*".IndexOf(c) >= 0 ? '_' : c).ToArray());
        clean = clean.TrimStart('.', ' ');
        while (Encoding.UTF8.GetByteCount(clean) > 180)
            clean = clean.Substring(0, clean.Length - (clean.Length > 1 && char.IsLowSurrogate(clean[clean.Length - 1]) ? 2 : 1));
        clean = clean.TrimEnd('.', ' ');
        /* Names that Windows keeps for devices */
        if (Regex.IsMatch(clean, @"\A(CON|PRN|AUX|NUL|COM\d|LPT\d)(\.|\z)", RegexOptions.IgnoreCase)) clean = "_" + clean;
        return clean == "" ? "torrent" : clean;
    }
}
