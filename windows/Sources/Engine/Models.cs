using System;
using System.Collections.Generic;
using System.Linq;
using System.Runtime.Serialization;

namespace GreenRoom.Engine;

/// What is saved about a torrent
[DataContract]
public sealed record Torrent
{
    [DataMember] public string Id { get; set; } = "";
    [DataMember] public string Name { get; set; } = "";
    [DataMember] public string DownloadPath { get; set; } = "";
    /// Milliseconds since 1970
    [DataMember] public long DateAdded { get; set; }
    [DataMember(EmitDefaultValue = false)] public string? Error { get; set; }
    [DataMember] public bool ManuallyPaused { get; set; }
    /// Until the metadata has arrived
    [DataMember(EmitDefaultValue = false)] public string? Magnet { get; set; }
    /// It has finished before, so that is never reported again
    [DataMember] public bool HasFinished { get; set; }
    [DataMember] public bool SequentialDownload { get; set; }
    [DataMember] public bool FirstLastPiecePriority { get; set; }
    /// 1 is high, 0 is normal, -1 is low
    [DataMember] public int Priority { get; set; }

    public bool IsDownloadingMetadata => Magnet != null;
}

public enum StateCode
{
    /// Not loaded (yet)
    Stopped,
    Paused, Queued, Checking, Downloading, DownloadingMetadata, Finished, Seeding, Unknown
}

public enum PeerSearch { None, Searching, PeersFound, NoPeers, NoAnswer }

/// One line in the list
public sealed record TorrentInfo
{
    public const long MaxEta = 8_640_000;

    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public long DateAdded { get; set; }
    public string? Error { get; set; }
    public StateCode State { get; set; }
    public int Progress { get; set; }
    public long ReceivedBytes { get; set; }
    public long UploadedBytes { get; set; }
    public long TotalBytes { get; set; }
    public long DownloadSpeed { get; set; }
    public long UploadSpeed { get; set; }
    public long Eta { get; set; } = MaxEta;
    public int TotalPeers { get; set; }
    public int Peers { get; set; }
    public bool SequentialDownload { get; set; }
    public bool FirstLastPiecePriority { get; set; }
    public bool Stalled { get; set; }
    public bool WaitingForCheck { get; set; }
    public PeerSearch PeerSearch { get; set; }
    public int Priority { get; set; }
    public bool IsFinished { get; set; }

    /// Changes that are shown at once and not only with the next update of the numbers
    internal bool HasSameState(TorrentInfo other) =>
        Id == other.Id && State == other.State && Stalled == other.Stalled
        && WaitingForCheck == other.WaitingForCheck && PeerSearch == other.PeerSearch
        && Priority == other.Priority && Name == other.Name && Error == other.Error;
}

/// More numbers, only for the torrent whose details are open
public sealed class AdvancedTorrentInfo
{
    public int TotalSeeds, Seeds, TotalLeechers, Leechers, DownloadedPieces;
    public double ShareRatio, Availability;
    public long ActiveTime, SeedingTime;
    public long[] FilesReceivedBytes = Array.Empty<long>();
    public double[] FilesAvailability = Array.Empty<double>();
}

public sealed record TorrentFile(int Index, string Path, long Size);

public sealed class MetaInfo
{
    public string Name = "", Hash = "", Comment = "", CreatedBy = "";
    /// Seconds since 1970, 0 if unknown
    public long CreationDate;
    public long Size;
    public int PieceLength, Pieces;
    /// How many entries the engine counts. Some torrents contain fillers that aren't listed in "Files"
    public int FileCount;
    public TorrentFile[] Files = Array.Empty<TorrentFile>();

    public MetaInfo() { }
    internal MetaInfo(GRInfo info)
    {
        Name = info.Name;
        Hash = info.HashString;
        Comment = info.Comment;
        CreatedBy = info.Creator;
        CreationDate = info.CreationDate;
        Size = info.TotalSize;
        PieceLength = info.PieceLength;
        Pieces = info.NumPieces;
        FileCount = info.Files.Length;
        Files = info.Files.Select((f, i) => (f, i)).Where(x => !x.f.IsPad).Select(x => new TorrentFile(x.i, x.f.Path, x.f.Size)).ToArray();
    }
}

public enum FilePriority { Ignore = 0, Low = 1, Normal = 4, High = 7 }

public sealed record TrackerInfo
{
    public enum Condition { Unknown, Working, Updating, NotContacted, NotWorking }
    public string Url { get; }
    public string Message { get; } = "";
    public int Tier { get; }
    public Condition Status { get; }

    internal TrackerInfo(GRTracker t)
    {
        Url = t.Url;
        Tier = t.Tier;
        string answer = t.Announces.FirstOrDefault(a => a.Message != "")?.Message ?? "";
        string error = t.Announces.FirstOrDefault(a => a.LastError != "")?.LastError ?? "";
        bool failed = t.Announces.Any(a => !a.Updating && a.Fails > 0);
        bool ok = t.Announces.Any(a => !a.Updating && a.Fails == 0);
        /* The order matters. Each tracker is asked for up to two hashes, and an unused one never fails */
        if (t.Announces.Length == 0) Status = Condition.Unknown;
        else if (t.Announces.Any(a => a.Updating)) Status = Condition.Updating;
        else if (ok && t.Verified) { Status = Condition.Working; Message = answer; }
        else
        {
            Status = failed ? Condition.NotWorking : Condition.NotContacted;
            Message = answer == "" ? error : answer;
        }
    }
}

public sealed record PeerInfo
{
    public enum Kind { Bittorrent, Web, Utp }
    public enum Safety { Unknown, NotEncrypted, Encrypted }
    public string Ip { get; }
    public int Port { get; }
    public string Client { get; }
    public long TotalDownload { get; }
    public long TotalUpload { get; }
    public int DownSpeed { get; }
    public int UpSpeed { get; }
    public int Progress { get; }
    public double Relevance { get; }
    public Kind Connection { get; }
    public Safety Security { get; }

    internal PeerInfo(GRPeer p)
    {
        Ip = p.Ip;
        Port = p.Port;
        Client = p.Client;
        TotalDownload = p.TotalDownload;
        TotalUpload = p.TotalUpload;
        DownSpeed = p.DownSpeed;
        UpSpeed = p.UpSpeed;
        Progress = p.ProgressPpm / 10000;
        Relevance = p.Relevance;
        Connection = p.IsUtp ? Kind.Utp : p.IsWebSeed ? Kind.Web : Kind.Bittorrent;
        Security = !p.IsConnected ? Safety.Unknown : p.IsEncrypted ? Safety.Encrypted : Safety.NotEncrypted;
    }
}

public struct SessionStats
{
    public long DhtNodes;
    public int Port;
    /// Since the app was started
    public long Downloaded, Uploaded;
}

public enum AddProblem { AlreadyExists, WrongMagnet, WrongFile, MissingFile, WrongLink, LinkFailed, NotRunning }

public sealed class AddException : Exception
{
    public AddProblem Problem { get; }
    /// Of the torrent that is already in the list
    public string TorrentName { get; }
    public AddException(AddProblem problem, string name = "") : base(problem.ToString()) { Problem = problem; TorrentName = name; }
}

/// The name of the torrent, or what went wrong
public sealed class AddResult
{
    public string Name = "";
    public AddProblem? Problem;
}

public enum EngineEventType
{
    Added, Loaded, Removed, Finished, StateChanged, Paused, Resumed, Moving, Moved, Failed, MetadataLoaded,
    Updated, SessionError, NatError, RestoreError
}

/// Everything that happens and that other parts want to know. Text is the torrent, or the message of an error
public sealed record EngineEvent(EngineEventType Type, string Text = "", bool Success = true);
