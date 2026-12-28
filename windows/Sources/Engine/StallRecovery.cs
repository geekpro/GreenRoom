using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Linq;
using System.Net.NetworkInformation;
using System.Runtime.InteropServices;

namespace GreenRoom.Engine;

/// Gets downloads going again that make no progress, and reconnects when the network comes back
/// or the PC wakes up.
///
/// Everything runs on the thread of the rules. Paused, queued, checked and finished torrents are
/// never touched, and nothing is rechecked.
internal sealed class StallRecovery
{
    /* Seconds */
    private const double CheckInterval = 5, SavePeersInterval = 60;
    /// Wi-Fi reports itself as connected slightly before it really works
    private const double NetworkSettleTime = 3;
    /// The first attempt after 3 minutes without progress, then less and less often
    private static readonly double[] RetryAfterMinutes = { 3, 5, 10, 20, 30 };
    private const double SearchCheckInterval = 1, MinSearchTime = 4, MaxSearchTime = 30;
    /// How long the result stays, if the torrent isn't stalled
    private const double ResultTime = 15;

    private sealed record Search(PeerSearch State, double StartTime, double DoneTime);

    private sealed class Watch
    {
        public long ArrivedBytes = -1;
        public double NextRetry, NextSavePeers;
        public int Attempts;
    }

    private readonly TorrentSession session;
    private readonly Settings settings;
    /// Shorter in the tests
    private readonly double minute;
    private readonly Dictionary<string, Watch> watched = new();
    private readonly ConcurrentDictionary<string, bool> stalled = new();
    private readonly ConcurrentDictionary<string, Search> searches = new();
    private readonly List<SerialQueue.Item> timers = new();
    /// Null without a network
    private string? currentNetwork;
    /// False until the first network is known: the engine has just connected through it by itself
    private bool networkKnown;
    /// Of several events in a row only the last one counts
    private int networkChange;

    public StallRecovery(TorrentSession session, Settings settings, double minute)
    {
        this.session = session;
        this.settings = settings;
        this.minute = minute;
    }

    /* From any thread */

    public bool IsStalled(string id) => stalled.ContainsKey(id);

    public PeerSearch SearchOf(string id) => searches.TryGetValue(id, out var s) ? s.State : PeerSearch.None;

    /// Asks the trackers and DHT for peers now. Trackers that were asked a moment ago are asked as soon
    /// as they allow it
    public void SearchPeers(string[] ids)
    {
        foreach (string id in ids) ShowSearch(id);
        session.Notify(new EngineEvent(EngineEventType.Updated));
        session.Queue.Async(() => { foreach (string id in ids) session.Task(id)?.RequestTrackerAnnounce(); });
    }

    private void ShowSearch(string id) => searches[id] = new Search(PeerSearch.Searching, Clock.Now, 0);

    /* On the thread of the rules */

    public void Start()
    {
        timers.Add(session.Queue.Every(CheckInterval, Check));
        timers.Add(session.Queue.Every(SearchCheckInterval, UpdateSearches));
        NetworkChange.NetworkAddressChanged += NetworkChanged;
        HandleNetwork();
    }

    public void Stop()
    {
        NetworkChange.NetworkAddressChanged -= NetworkChanged;
        foreach (var timer in timers) timer.Cancel();
        timers.Clear();
        networkChange++;
        stalled.Clear();
        searches.Clear();
    }

    private void NetworkChanged(object? sender, EventArgs e) => session.Queue.Async(HandleNetwork);

    [DllImport("iphlpapi.dll")] private static extern int GetBestInterface(uint address, out int index);

    /// The network that leads to the internet, or null. Only asks Windows, nothing is sent
    private static string? Network()
    {
        try
        {
            var up = NetworkInterface.GetAllNetworkInterfaces()
                .Where(n => n.OperationalStatus == OperationalStatus.Up && n.NetworkInterfaceType != NetworkInterfaceType.Loopback).ToArray();
            string Describe(NetworkInterface n) => n.Id + " " + string.Join(" ", n.GetIPProperties().GatewayAddresses.Select(g => g.Address.ToString()).OrderBy(g => g, StringComparer.Ordinal));
            if (GetBestInterface(0x08080808, out int index) == 0)
                foreach (var n in up)
                    if (n.Supports(NetworkInterfaceComponent.IPv4) && n.GetIPProperties().GetIPv4Properties()?.Index == index) return Describe(n);
            /* Only IPv6 */
            return up.Where(n => n.GetIPProperties().GatewayAddresses.Count > 0).Select(Describe).FirstOrDefault();
        }
        catch (NetworkInformationException) { return null; }
    }

    private void HandleNetwork()
    {
        string? network = Network();
        bool isFirst = !networkKnown, isSame = network == currentNetwork;
        networkKnown = true;
        currentNetwork = network;
        if (network == null) { if (isFirst || !isSame) Log.Info("Network lost"); }
        else if (!isFirst && !isSame) ReconnectSoon("New network");
    }

    /// Also when the PC has woken up: all connections are dead then, but the network can be the same
    public void ReconnectSoon(string reason)
    {
        int change = ++networkChange;
        session.Queue.After(NetworkSettleTime, () =>
        {
            if (change != networkChange) return;
            if (networkKnown && currentNetwork == null) return; /* Its return takes care of it */
            Log.Info($"{reason}, reconnecting");
            ReconnectAll();
        });
    }

    private void ReconnectAll()
    {
        if (!settings.StallRecovery || !session.IsRunning) return;
        session.ReopenNetworkSockets();
        double time = Clock.Now;
        foreach (var task in session.AllTasks)
        {
            if (session.Snapshot(task.Id)?.State is not (StateCode.Downloading or StateCode.DownloadingMetadata or StateCode.Seeding)) continue;
            task.Reconnect();
            if (watched.TryGetValue(task.Id, out var watch))
            {
                /* Start over: earlier attempts failed because there was no network */
                watch.Attempts = 0;
                watch.NextRetry = time + RetryDelay(0);
            }
        }
    }

    private void UpdateSearches()
    {
        double time = Clock.Now;
        bool changed = false;
        foreach (var pair in searches.ToArray())
        {
            var (id, search) = (pair.Key, pair.Value);
            if (session.Task(id) is not { } task || session.Snapshot(id) is not { Paused: false } snapshot)
            {
                searches.TryRemove(id, out _);
                changed = true;
                continue;
            }
            if (search.State != PeerSearch.Searching)
            {
                if (time - search.DoneTime > ResultTime && !IsStalled(id))
                {
                    searches.TryRemove(id, out _);
                    changed = true;
                }
            }
            else if (time - search.StartTime >= MinSearchTime)
            {
                var trackers = task.Trackers();
                if (trackers.Any(t => t.Status == TrackerInfo.Condition.Updating) && time - search.StartTime < MaxSearchTime) continue;
                bool answered = trackers.Any(t => t.Status == TrackerInfo.Condition.Working);
                /* Not if it was asked again in the meantime */
                searches.TryUpdate(id, search with
                {
                    DoneTime = time,
                    State = snapshot.TotalPeers > 0 ? PeerSearch.PeersFound : answered ? PeerSearch.NoPeers : PeerSearch.NoAnswer
                }, search);
                changed = true;
            }
        }
        if (changed) session.Notify(new EngineEvent(EngineEventType.Updated));
    }

    private void Check()
    {
        if (!settings.StallRecovery || !session.IsRunning)
        {
            watched.Clear();
            stalled.Clear();
            return;
        }
        double time = Clock.Now;
        var existing = new HashSet<string>();
        foreach (var task in session.AllTasks)
        {
            if (session.Snapshot(task.Id) is not { State: StateCode.Downloading or StateCode.DownloadingMetadata } snapshot) continue;
            existing.Add(task.Id);
            Check(task, snapshot, time);
        }
        /* Paused, finished or removed. When resumed, the time starts from the beginning */
        foreach (string id in watched.Keys.Where(k => !existing.Contains(k)).ToArray()) watched.Remove(id);
        foreach (string id in stalled.Keys.Where(k => !existing.Contains(k))) stalled.TryRemove(id, out _);
    }

    private void Check(TorrentDownload task, TorrentSnapshot snapshot, double time)
    {
        string id = task.Id;
        if (!watched.TryGetValue(id, out var watch)) watched[id] = watch = new Watch();
        /* The torrent was loaded again and counts from zero */
        if (snapshot.ArrivedBytes < watch.ArrivedBytes) watch.ArrivedBytes = -1;
        if (snapshot.ArrivedBytes > watch.ArrivedBytes)
        {
            watch.ArrivedBytes = snapshot.ArrivedBytes;
            watch.Attempts = 0;
            watch.NextRetry = time + RetryDelay(0);
            if (stalled.TryRemove(id, out _))
            {
                searches.TryRemove(id, out _);
                Log.Info($"{id} continues");
            }
            if (time >= watch.NextSavePeers && snapshot.ConnectedPeers > 0)
            {
                watch.NextSavePeers = time + SavePeersInterval;
                task.RememberPeers();
            }
        }
        else if (time >= watch.NextRetry)
        {
            stalled[id] = true;
            watch.Attempts++;
            watch.NextRetry = time + RetryDelay(watch.Attempts);
            if (networkKnown && currentNetwork == null)
            {
                Log.Info($"{id} is stalled, but there is no network");
                return;
            }
            Log.Info($"{id} is stalled, attempt {watch.Attempts}");
            ShowSearch(id);
            task.Reconnect();
        }
    }

    private double RetryDelay(int attempts) => RetryAfterMinutes[Math.Min(attempts, RetryAfterMinutes.Length - 1)] * minute;
}
