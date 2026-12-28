using System;
using System.Collections.Generic;
using System.Linq;

namespace GreenRoom.Engine;

/// Calls back when a download has finished and nothing else is left to download.
///
/// Paused torrents don't count. Stalled, queued, checking and all other unfinished ones do. Pausing
/// or removing the last torrent, or opening the app with nothing to do, never counts as finishing.
internal sealed class DownloadsCompletedListener
{
    /// The engine reports the last changes, e.g. of the other torrents, within this time
    private const double SettleTime = 3; /* s */

    private readonly TorrentSession session;
    private readonly Action completed;
    /*
     * The engine also reports complete torrents as finished when they are loaded
     * at the start or were checked. A download has only finished if data
     * has arrived since the last time.
     */
    private readonly Dictionary<string, long> arrivedBefore = new();
    private bool hasFinished;
    private SerialQueue.Item? check;

    public DownloadsCompletedListener(TorrentSession session, Action completed)
    {
        this.session = session;
        this.completed = completed;
    }

    /// On the thread of the rules
    public void TorrentFinished(string id)
    {
        long arrived = session.Task(id)?.Handle.Status().TotalPayloadDownload ?? 0;
        if (arrived > (arrivedBefore.TryGetValue(id, out long before) ? before : 0)) hasFinished = true;
        arrivedBefore[id] = arrived;
        /* The last one can also turn out to be complete after a recheck */
        if (!hasFinished) return;
        check?.Cancel();
        check = session.Queue.After(SettleTime, () => { if (IsNothingLeft) completed(); });
    }

    private bool IsNothingLeft => session.Store.All.All(torrent =>
        session.Snapshot(torrent.Id) is { } snapshot
            ? snapshot.Finished || snapshot.Paused
            /* Can't be loaded because of an error, so it would never finish */
            : torrent.Error != null || torrent.ManuallyPaused);
}
