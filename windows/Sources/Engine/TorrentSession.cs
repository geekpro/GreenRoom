using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Linq;

namespace GreenRoom.Engine;

/// The engine and all torrents in it. Everything that changes something runs on one thread, "Queue"
internal sealed class TorrentSession
{
    /// How long "paused" is shown although the engine hasn't confirmed it, in seconds
    private const double MinPauseTime = 1.5, MaxPauseTime = 30;
    private const double StateSaveInterval = 600, FirstStateSave = 120;
    /// The longest wait for files that are being moved or saved when the app ends
    private const double CriticalWorkTimeout = 30, TrackerGoodbyeTimeout = 5;

    /// Pause or resume was pressed, but the engine hasn't reported it yet
    private sealed record PauseRequest(bool Paused, double Time);

    public SerialQueue Queue { get; } = new("Rules");
    public Store Store { get; }
    private SessionSettings settings;
    /// For the tests: values that go to the engine last
    private readonly Dictionary<string, object> overrides;
    private readonly bool limitLocalPeers;
    private volatile GRSession? engine;
    private readonly ConcurrentDictionary<string, TorrentDownload> tasks = new();
    private readonly ConcurrentDictionary<string, TorrentSnapshot> snapshots = new();
    private readonly ConcurrentDictionary<string, PauseRequest> pauseRequests = new();
    private event Action<EngineEvent> Observers = _ => { };
    private volatile int listenPort = -1;
    private readonly object statsGate = new();
    private SessionStats stats;
    private readonly UploadOverhead uploadOverhead = new();
    public FastReconnect FastReconnect { get; }
    /// Torrents that the user has added, in contrast to those of the last session
    private readonly HashSet<string> newTorrents = new();
    private Queue<string> restoreQueue = new();
    /// Files of completed torrents that were removed from the list. They must never be deleted
    private readonly Dictionary<string, HashSet<string>> keptFiles = new();
    /// Torrents that are being deleted with their files, so they don't protect each other's files
    private readonly HashSet<string> deletedWithFiles = new();
    private Action? stopCompletion;
    private volatile bool stopping;

    public TorrentSession(Store store, SessionSettings settings, Dictionary<string, object> overrides, bool limitLocalPeers)
    {
        Store = store;
        this.settings = settings;
        this.overrides = overrides;
        this.limitLocalPeers = limitLocalPeers;
        FastReconnect = new FastReconnect(Queue, () => this.settings.EncryptionRequired, Apply);
    }

    public bool IsRunning => !stopping;
    public SessionStats SessionStats { get { lock (statsGate) { var s = stats; s.Port = listenPort; return s; } } }

    /* Start and stop */

    public void Start() => Queue.Async(() =>
    {
        var values = SessionSettings.StartValues();
        foreach (var v in settings.Values(uploadOverhead.Allowance).Concat(overrides)) values[v.Key] = v.Value;
        engine = new GRSession(values, Store.EngineState, Receive);
        if (limitLocalPeers) engine.LimitLocalPeers();
        SaveStateLater(FirstStateSave);
        restoreQueue = new(Store.All.Select(t => t.Id));
        RestoreNext();
    });

    private void SaveStateLater(double delay) => Queue.After(delay, () =>
    {
        if (!IsRunning || engine == null) return;
        /* The known DHT nodes, so the next start finds peers faster */
        Store.SaveEngineState(engine.DhtState());
        SaveStateLater(StateSaveInterval);
    });

    /// Saves everything, says goodbye to the trackers and calls back when nothing is left
    public void Stop(Action completion) => Queue.Async(() =>
    {
        if (stopCompletion != null) return;
        stopCompletion = completion;
        stopping = true;
        FastReconnect.Stop();
        restoreQueue.Clear();
        foreach (var task in tasks.Values)
            if (!task.HasMissingFiles && task.Handle.NeedsSaveResumeData) task.SaveResumeData(true);
        Queue.After(CriticalWorkTimeout, FinishStop);
        CheckStopped();
    });

    public void CheckStopped()
    {
        if (stopCompletion != null && !tasks.Values.Any(t => t.IsBusy)) FinishStop();
    }

    private void FinishStop()
    {
        if (stopCompletion is not { } completion) return;
        if (engine is { } e)
        {
            Store.SaveEngineState(e.DhtState());
            engine = null;
            tasks.Clear();
            snapshots.Clear();
            e.Stop(TrackerGoodbyeTimeout);
            Store.WaitUntilSaved();
        }
        stopCompletion = null;
        completion();
    }

    /* Who wants to know */

    public void Observe(Action<EngineEvent> observer) => Observers += observer;
    public void Notify(EngineEvent e) => Observers(e);
    private void Notify(EngineEventType type, string text = "") => Observers(new EngineEvent(type, text));

    /* Settings */

    public SessionSettings CurrentSettings => settings with { };

    private void Apply(Dictionary<string, object> values)
    {
        if (engine is not { } e) return;
        var all = new Dictionary<string, object>(values);
        foreach (var v in overrides) all[v.Key] = v.Value;
        e.Apply(all);
    }

    public void SetSettings(SessionSettings changed)
    {
        bool required = !settings.EncryptionRequired && changed.EncryptionRequired;
        bool released = settings.EncryptionRequired && !changed.EncryptionRequired;
        settings = changed;
        /* The engine ignores equal values */
        Apply(changed.Values(uploadOverhead.Allowance));
        if (required)
        {
            /* The engine applies it only to new connections, so close the existing ones */
            foreach (var task in tasks.Values) task.RenewConnections();
        }
        else if (released)
        {
            /* By itself the engine would call the peers that were refused only after minutes */
            foreach (var task in tasks.Values) task.Reconnect();
            FastReconnect.AllowAll();
        }
    }

    /* Events of the engine */

    /// On the engine's own thread, which delivers every event. Only copies the numbers
    private void Receive(GREvent e)
    {
        switch (e.Type)
        {
            case GREventType.StateUpdate:
                foreach (var status in e.Statuses)
                    if (tasks.ContainsKey(status.Id)) snapshots[status.Id] = new TorrentSnapshot(status);
                Notify(EngineEventType.Updated);
                break;
            case GREventType.ListenSucceeded:
                listenPort = e.Port;
                break;
            default:
                Queue.Async(() => Handle(e));
                break;
        }
    }

    private void Handle(GREvent e)
    {
        switch (e.Type)
        {
            case GREventType.TorrentAdded:
                HandleAdded(e);
                break;
            case GREventType.Removed:
                if (tasks.TryRemove(e.Id, out var removed)) removed.HandleRemoved();
                snapshots.TryRemove(e.Id, out _);
                Notify(EngineEventType.Removed, e.Id);
                break;
            case GREventType.Stats:
                lock (statsGate)
                {
                    stats.DhtNodes = e.DhtNodes;
                    stats.Downloaded = e.ReceivedBytes;
                    stats.Uploaded = e.SentBytes;
                }
                if (uploadOverhead.Update(e.SentBytes, e.SentPayloadBytes, Clock.Now) && settings.UploadRateLimit > 0)
                    Apply(new() { ["upload_rate_limit"] = settings.UploadRateLimit + uploadOverhead.Allowance });
                break;
            case GREventType.SessionError or GREventType.ListenFailed:
                if (SessionErrors.IsNonCritical(e)) break;
                Log.Error($"Session error: {SessionErrors.Message(e)}");
                if (!SessionErrors.Skip(e)) Notify(EngineEventType.SessionError, SessionErrors.Message(e));
                break;
            case GREventType.PortMapError:
                if (SessionErrors.IsNonCritical(e)) break;
                Log.Info($"Router error: {SessionErrors.Message(e)}");
                Notify(EngineEventType.NatError, SessionErrors.Message(e));
                break;
            default:
                Task(e.Id)?.Receive(e);
                break;
        }
    }

    private void HandleAdded(GREvent e)
    {
        string id = e.Id;
        if (e.Torrent is not { } handle || Store[id] == null || !IsRunning)
        {
            if (e.Torrent == null) FailRestore(id, e.ErrorMessage);
            newTorrents.Remove(id);
            RestoreNext();
            return;
        }
        tasks[id] = new TorrentDownload(this, handle, id);
        /* A newer one may have arrived in between */
        snapshots.TryAdd(id, new TorrentSnapshot(handle.Status()));
        FastReconnect.Start();
        handle.SetMaxConnections(SessionSettings.ConnectionsLimitPerTorrent);
        handle.SetMaxUploads(SessionSettings.UploadsLimitPerTorrent);
        Notify(newTorrents.Remove(id) ? EngineEventType.Added : EngineEventType.Loaded, id);
        RestoreNext();
    }

    /* The torrents of the last session, one after the other */

    private void RestoreNext()
    {
        while (IsRunning && restoreQueue.Count > 0 && engine is { } e)
        {
            string id = restoreQueue.Dequeue();
            if (Store[id] is not { } torrent || Task(id) != null || newTorrents.Contains(id)) continue;
            /*
             * What was paused by hand stays paused, and everything else goes on. The saved data of the
             * engine can be older than the last click, so only the own list counts
             */
            try
            {
                if (torrent.Magnet != null)
                    e.AddMagnet(torrent.Magnet, id, torrent.DownloadPath, MagnetFlags(torrent.ManuallyPaused, torrent.SequentialDownload));
                else
                    e.AddResumeData(Store.ResumeData(id) ?? throw new GRException("Fast resume data not found"), id,
                        torrent.ManuallyPaused ? GRFlags.Paused : GRFlags.AutoManaged);
                return;
            }
            catch (GRException error) { FailRestore(id, error.Message); }
        }
    }

    private void FailRestore(string id, string message)
    {
        Log.Error($"Unable to restore {id}: {message}");
        Store.Update(id, t => t.Error = message);
        Notify(EngineEventType.RestoreError, id);
    }

    /// Without the queue until it is known what to download
    private static GRFlags MagnetFlags(bool paused, bool sequential) =>
        (paused ? GRFlags.Paused : 0) | (sequential ? GRFlags.Sequential : 0);

    /* Adding */

    private Torrent? Known(string hash, string hashV1) => Store[hash] ?? (hashV1 == "" ? null : Store[hashV1]);

    private Torrent NewTorrent(string id, string name, string folder, string? magnet)
    {
        /* The user downloads it again and may want to delete it again */
        keptFiles.Remove(id);
        deletedWithFiles.Remove(id);
        return new Torrent { Id = id, Name = name, DownloadPath = folder, DateAdded = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), Magnet = magnet };
    }

    /// Returns the name
    public string AddMagnet(string uri, string folder)
    {
        if (engine is not { } e || !IsRunning) throw new AddException(AddProblem.NotRunning);
        GRMagnet magnet;
        try { magnet = new GRMagnet(uri); } catch (GRException) { throw new AddException(AddProblem.WrongMagnet); }
        string id = magnet.HashString, name = magnet.Name == "" ? id : magnet.Name;
        if (Known(id, magnet.HashV1) is { } known)
        {
            Merge(known.Id, magnet.Trackers.Select(t => (t, 0)), magnet.WebSeeds);
            throw new AddException(AddProblem.AlreadyExists, known.Name);
        }
        Store.Add(NewTorrent(id, name, folder, uri));
        newTorrents.Add(id);
        try { e.AddMagnet(uri, id, folder, GRFlags.None); }
        catch (GRException)
        {
            newTorrents.Remove(id);
            Store.Delete(id);
            throw new AddException(AddProblem.WrongMagnet);
        }
        return name;
    }

    public string AddTorrentFile(byte[] data, string folder)
    {
        if (engine is not { } e || !IsRunning) throw new AddException(AddProblem.NotRunning);
        GRInfo info;
        try { info = GRInfo.Read(data); } catch (GRException) { throw new AddException(AddProblem.WrongFile); }
        string id = info.HashString;
        if (Known(id, info.HashV1) is { } known)
        {
            Merge(known.Id, info.Trackers.Select((t, i) => (t, i < info.TrackerTiers.Length ? info.TrackerTiers[i] : 0)), info.WebSeeds);
            throw new AddException(AddProblem.AlreadyExists, known.Name);
        }
        Store.Add(NewTorrent(id, info.Name, folder, null));
        newTorrents.Add(id);
        try { e.AddTorrent(data, id, folder, GRFlags.AutoManaged); }
        catch (GRException)
        {
            newTorrents.Remove(id);
            Store.Delete(id);
            throw new AddException(AddProblem.WrongFile);
        }
        return info.Name;
    }

    /// It keeps its settings and its choice of files, and continues
    private void Merge(string id, IEnumerable<(string, int)> trackers, string[] webSeeds)
    {
        if (Task(id) is not { } task) return;
        task.AddTrackers(trackers, webSeeds);
        task.ResumeManually();
    }

    /* Removing */

    public void DeleteTorrent(string id, bool withFiles)
    {
        if (!IsRunning) return;
        if (Task(id) is not { } task)
        {
            if (Store[id] is not { } torrent) return;
            /* Not loaded because of an error, but its files may still be there */
            var saved = withFiles && !torrent.HasFinished ? SavedFiles(id) : new();
            Store.Delete(id);
            if (saved.Count > 0)
            {
                var mine = UnsharedFiles(id, saved);
                Store.Writer.Async(() => DownloadedFiles.Delete(mine, torrent.DownloadPath));
            }
            Notify(EngineEventType.Removed, id);
            return;
        }
        /* The torrent may have been completed while the user was deciding */
        if (Snapshot(id)?.Finished == true)
        {
            keptFiles[id] = new(task.FileList().Keys);
            task.Remove();
            return;
        }
        if (!withFiles) { task.Remove(); return; }
        deletedWithFiles.Add(id);
        var files = task.FileList();
        var unshared = UnsharedFiles(id, files);
        if (unshared.Count == files.Count) task.RemoveWithAllFiles();
        /* Some files belong to another torrent too, so the engine must not delete all of them */
        else task.Remove(unshared);
    }

    public void Remove(GRTorrent handle, bool withFiles) => engine?.Remove(handle, withFiles);

    private Dictionary<string, string> SavedFiles(string id) =>
        DownloadedFiles.List(Store.ResumeData(id) is { } data ? GRResumeData.FilePaths(data) : Array.Empty<string>());

    /// Files that no other torrent uses
    private Dictionary<string, string> UnsharedFiles(string id, Dictionary<string, string> files)
    {
        var result = new Dictionary<string, string>(files);
        foreach (var other in Store.All)
        {
            if (other.Id == id || deletedWithFiles.Contains(other.Id)) continue;
            foreach (string key in (Task(other.Id)?.FileList() ?? SavedFiles(other.Id)).Keys) result.Remove(key);
        }
        foreach (string key in keptFiles.Values.SelectMany(k => k)) result.Remove(key);
        return result;
    }

    /* Reading. From any thread */

    public TorrentDownload? Task(string id) => tasks.TryGetValue(id, out var t) ? t : null;

    public TorrentDownload[] AllTasks => tasks.Values.ToArray();

    public TorrentSnapshot? Snapshot(string id)
    {
        if (!snapshots.TryGetValue(id, out var snapshot)) return null;
        if (!pauseRequests.TryGetValue(id, out var request)) return snapshot;
        double age = Clock.Now - request.Time;
        if (age > MaxPauseTime || (age > MinPauseTime && snapshot.Paused == request.Paused))
        {
            /* Only this one, not a newer one */
            ((ICollection<KeyValuePair<string, PauseRequest>>)pauseRequests).Remove(new(id, request));
            return snapshot;
        }
        return snapshot.WithPaused(request.Paused);
    }

    public void RequestTorrentUpdates() => Queue.Async(() => { if (IsRunning) engine?.RequestStatusUpdates(); });

    /* Pause, priority, network */

    /// From any thread. It is shown at once: the engine can be busy with other work for seconds
    public void SetPausedManually(string[] ids, bool paused)
    {
        var request = new PauseRequest(paused, Clock.Now);
        foreach (string id in ids) if (Task(id) != null) pauseRequests[id] = request;
        Notify(EngineEventType.Updated);
        Queue.Async(() =>
        {
            foreach (string id in ids)
            {
                if (Task(id) is { } task) { if (paused) task.PauseManually(); else task.ResumeManually(); }
                /* Still being loaded. That looks into the list right before it starts */
                else Store.Update(id, t => t.ManuallyPaused = paused);
            }
        });
    }

    public void ReopenNetworkSockets() => engine?.ReopenNetworkSockets();

    /// Priority of whole torrents: 1 is high, 0 is normal, -1 is low
    public void ApplyPriorities()
    {
        if (!IsRunning) return;
        var queued = new List<(TorrentDownload Task, int Position, int Priority)>();
        foreach (var task in AllTasks)
        {
            int priority = Store[task.Id]?.Priority ?? 0;
            int connections = SessionSettings.ConnectionsLimitPerTorrent, uploads = SessionSettings.UploadsLimitPerTorrent;
            if (priority > 0) { connections *= 2; uploads *= 2; }
            else if (priority < 0) { connections = Math.Max(5, connections / 4); uploads = Math.Max(2, uploads / 4); }
            task.Handle.SetMaxConnections(connections);
            task.Handle.SetMaxUploads(uploads);
            int position = task.Handle.QueuePosition;
            /* Finished torrents have none */
            if (position >= 0) queued.Add((task, position, priority));
        }
        var present = queued.OrderBy(q => q.Position).ToArray();
        var wanted = queued.OrderByDescending(q => q.Priority).ThenBy(q => q.Position).ToArray();
        if (wanted.Select(w => w.Position).SequenceEqual(present.Select(p => p.Position))) return;
        for (int i = 0; i < wanted.Length; i++) wanted[i].Task.Handle.QueuePosition = i;
    }
}
