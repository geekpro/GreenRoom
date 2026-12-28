using System;

namespace GreenRoom.Engine;

/// Copy of the live values shown for one torrent.
///
/// The engine pushes these for all changed torrents at once, so the window never has to ask the
/// engine (and wait for its network thread) torrent by torrent.
internal sealed record TorrentSnapshot
{
    public StateCode State { get; set; }
    public int Progress { get; set; }
    public long ReceivedBytes { get; set; }
    /// Everything that came in since the start of the app, never gets smaller
    public long ArrivedBytes { get; set; }
    public long SentBytes { get; set; }
    public long TotalWanted { get; set; }
    public long DownloadSpeed { get; set; }
    public long UploadSpeed { get; set; }
    public long Eta { get; set; }
    public int TotalPeers { get; set; }
    public int ConnectedPeers { get; set; }
    public bool Finished { get; set; }
    /// By the user, not by the queue
    public bool Paused { get; set; }
    public bool HasMetadata { get; set; }
    /// Its turn to be checked hasn't come yet
    public bool WaitingForCheck { get; set; }

    public TorrentSnapshot(GRStatus s)
    {
        bool isPaused = s.Flags.HasFlag(GRFlags.Paused), autoManaged = s.Flags.HasFlag(GRFlags.AutoManaged);
        Finished = s.IsFinished;
        State = Code(s.State, isPaused, autoManaged, Finished);
        Paused = isPaused && !autoManaged;
        HasMetadata = s.HasMetadata;
        TotalWanted = s.TotalWanted;
        ArrivedBytes = s.TotalPayloadDownload;
        SentBytes = s.AllTimeUpload;
        ConnectedPeers = s.NumPeers;
        int swarm = s.NumComplete + s.NumIncomplete;
        TotalPeers = swarm > 0 ? swarm : s.ListPeers;

        /* While checking, the engine still reports the speed from before */
        DownloadSpeed = State != StateCode.Downloading ? 0 : s.DownloadRate;
        UploadSpeed = isPaused || State == StateCode.Checking ? 0 : s.UploadRate;
        ReceivedBytes = s.TotalDone;
        Progress = Math.Max(0, Math.Min(100, s.ProgressPpm / 10000));
        if (State == StateCode.Checking)
        {
            /* How much is checked, not how much is downloaded */
            WaitingForCheck = isPaused;
            ReceivedBytes = WaitingForCheck ? 0 : (long)(TotalWanted * (s.ProgressPpm / 1e6));
            Progress = WaitingForCheck ? 0 : Progress;
        }
        long left = TotalWanted - s.TotalWantedDone;
        if (State != StateCode.Downloading || (left > 0 && DownloadSpeed <= 0)) Eta = TorrentInfo.MaxEta;
        else Eta = left <= 0 ? 0 : Math.Min(left / DownloadSpeed, TorrentInfo.MaxEta);
    }

    /// How it looks as soon as the engine has done what the button was pressed for
    public TorrentSnapshot WithPaused(bool paused)
    {
        if (paused == Paused) return this;
        return this with
        {
            State = paused ? Finished ? StateCode.Finished : StateCode.Paused
                : !HasMetadata ? StateCode.DownloadingMetadata
                : Finished ? StateCode.Seeding : StateCode.Downloading,
            DownloadSpeed = 0, UploadSpeed = 0, Eta = TorrentInfo.MaxEta, Paused = paused, WaitingForCheck = false
        };
    }

    private static StateCode Code(GRState state, bool paused, bool autoManaged, bool finished)
    {
        bool checking = state is GRState.CheckingFiles or GRState.CheckingResumeData;
        if (paused)
        {
            /* The engine checks one torrent after another */
            if (checking && autoManaged) return StateCode.Checking;
            if (finished) return StateCode.Finished;
            /* Paused by the queue, not by the user: it starts by itself when a slot is free */
            return autoManaged ? StateCode.Queued : StateCode.Paused;
        }
        if (checking) return StateCode.Checking;
        if (state == GRState.DownloadingMetadata) return StateCode.DownloadingMetadata;
        if (finished) return StateCode.Seeding;
        return state == GRState.Downloading ? StateCode.Downloading : StateCode.Unknown;
    }
}
