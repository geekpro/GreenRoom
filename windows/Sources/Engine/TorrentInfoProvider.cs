using System;
using System.Linq;

namespace GreenRoom.Engine;

/// The list for the window.
///
/// It's built on a thread of its own at the user's refresh interval, from values that the engine
/// pushes for all torrents at once. Nothing here waits for the engine, so a busy engine can't freeze
/// the window and a busy window can't delay the engine.
internal sealed class TorrentInfoProvider
{
    /// Changes like pause or remove are shown almost at once, but bursts are merged into one update
    private const double EventUpdateDelay = 0.15; /* s */

    private readonly SerialQueue queue = new("List");
    private readonly Settings settings;
    private readonly Func<TorrentInfo[]> build;
    private readonly Action requestUpdates;
    private readonly Action<TorrentInfo[]> publish;
    private readonly object gate = new();
    private bool scheduled;
    private TorrentInfo[]? last;
    private double lastTime;
    private bool stopped;

    public TorrentInfoProvider(Settings settings, Func<TorrentInfo[]> build, Action requestUpdates, Action<TorrentInfo[]> publish)
    {
        this.settings = settings;
        this.build = build;
        this.requestUpdates = requestUpdates;
        this.publish = publish;
    }

    public void Start()
    {
        Schedule(0);
        queue.Async(Tick);
    }

    public void Stop() => queue.Async(() => stopped = true);

    public void Handle(EngineEvent e)
    {
        switch (e.Type)
        {
            case EngineEventType.Updated:
                Schedule(0);
                break;
            case EngineEventType.Added or EngineEventType.Loaded or EngineEventType.Removed or EngineEventType.StateChanged
                or EngineEventType.Paused or EngineEventType.Resumed or EngineEventType.RestoreError or EngineEventType.Failed:
                requestUpdates();
                Schedule(EventUpdateDelay);
                break;
        }
    }

    public void SavedDataChanged() => Schedule(EventUpdateDelay);

    private void Tick()
    {
        if (stopped) return;
        requestUpdates();
        /* Read again each time to apply a changed setting at once */
        queue.After(settings.RefreshInterval / 1000.0, Tick);
    }

    private void Schedule(double delay)
    {
        lock (gate)
        {
            if (scheduled) return;
            scheduled = true;
        }
        queue.After(delay, Update);
    }

    private void Update()
    {
        lock (gate) scheduled = false;
        if (stopped) return;
        var list = build();
        double time = Clock.Now;
        /* Between two updates only show real changes: added, removed, paused... */
        bool isDue = time - lastTime >= settings.RefreshInterval * 0.75 / 1000;
        bool changed = last == null || (isDue
            ? !list.SequenceEqual(last)
            : list.Length != last.Length || list.Zip(last, (a, b) => a.HasSameState(b)).Contains(false));
        if (!changed) return;
        last = list;
        lastTime = time;
        publish(list);
    }
}
