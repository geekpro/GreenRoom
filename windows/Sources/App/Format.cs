using System;
using System.Globalization;
using GreenRoom.Engine;

namespace GreenRoom.UI;

/// Numbers in words, exactly as Android writes them
internal static class Format
{
    private static readonly CultureInfo Plain = CultureInfo.InvariantCulture;
    public static string Number(double v, int digits) => v.ToString("F" + digits, Plain);

    /// Decimal units, like the other versions
    public static string Size(long bytes, bool isShort = false)
    {
        double value = Math.Max(0, bytes);
        string unit = "B";
        foreach (string next in new[] { "kB", "MB", "GB", "TB", "PB" })
        {
            if (value <= 900) break;
            value /= 1000;
            unit = next;
        }
        int digits = unit == "B" || value >= 100 ? 0 : value < 1 ? 2 : value < 10 ? isShort ? 1 : 2 : isShort ? 0 : 2;
        return $"{Number(value, digits)} {unit}";
    }

    private static string Kilobytes(long bytes) => $"{(long)Math.Round(bytes / 1000.0, MidpointRounding.AwayFromZero)} kB/s";

    public static string Download(long bytes)
    {
        double megabytes = bytes / 1e6;
        return megabytes < 1 ? Kilobytes(bytes) : $"{Number(megabytes, megabytes < 10 ? 2 : 1)} MB/s";
    }

    public static string TotalSpeeds(long download, long upload, bool stacked = false) =>
        $"↓ {Download(download)}{(stacked ? "\n" : " | ")}↑ {Kilobytes(upload)}";

    public static string TileSpeeds(long download, long upload) => $"↓ {Size(download, true)}/s   ↑ {Size(upload, true)}/s";

    public static string Count(int n, string one, string many) => $"{n} {(n == 1 ? one : many)}";

    public static string Duration(long seconds)
    {
        long d = seconds / 86400, h = seconds / 3600 % 24, m = seconds / 60 % 60, s = seconds % 60;
        return d > 0 ? $"{d} d. {h} h. {m} m" : h > 0 ? $"{h} h. {m} m. {s} s" : m > 0 ? $"{m} m. {s} s" : $"{s} s";
    }

    public static string Eta(long seconds) => seconds <= 0 || seconds >= TorrentInfo.MaxEta ? "∞" : Duration(seconds);

    public static string Date(long milliseconds)
    {
        var d = DateTimeOffset.FromUnixTimeMilliseconds(milliseconds).LocalDateTime;
        return $"{d.ToString("MMM d, yyyy")}, {d.ToString("T")}";
    }
}

/// The texts of a tile
internal sealed record TileTexts
{
    public string State { get; }
    public string Note { get; }
    public string Numbers { get; }
    public string Speeds { get; }
    public string Error { get; }

    public TileTexts(TorrentInfo t)
    {
        State = Word(t);
        Note = Reason(t);
        Numbers = Rest(t);
        Speeds = Format.TileSpeeds(t.DownloadSpeed, t.UploadSpeed);
        Error = ErrorOf(t);
    }

    public static string ErrorOf(TorrentInfo t) => t.Error == null ? "" : $"Error: {t.Error}";

    private static string Word(TorrentInfo t)
    {
        string word = t.State switch
        {
            StateCode.Downloading => t.Stalled ? "Stalled" : "Downloading",
            StateCode.Seeding => "Seeding",
            StateCode.Paused or StateCode.Finished => "Paused",
            StateCode.Checking => "Checking",
            StateCode.DownloadingMetadata => "Getting metadata",
            StateCode.Queued => "Queued",
            StateCode.Stopped => t.Error == null ? "Loading" : "Stopped",
            _ => "Loading"
        };
        return t.TotalBytes <= 0 ? word : $"{word}, {t.Progress}%";
    }

    /// What a check waits for, or what the search for peers has found
    private static string Reason(TorrentInfo t) => t.WaitingForCheck ? "waiting for its turn" : t.PeerSearch switch
    {
        PeerSearch.Searching => "looking for peers",
        PeerSearch.NoPeers => "no peers found",
        PeerSearch.NoAnswer => "no tracker answered",
        /* Found are those a tracker named. Many of them can't be reached or have left */
        PeerSearch.PeersFound => $"{Format.Count(Math.Max(t.TotalPeers, t.Peers), "peer", "peers")} found, {(t.Peers > 0 ? $"{t.Peers} connected" : "none connected")}",
        _ => ""
    };

    /// How much of how much, how long it still takes, and the connected peers
    private static string Rest(TorrentInfo t)
    {
        string amount = Amount(t);
        bool isActive = t.State is StateCode.Downloading or StateCode.DownloadingMetadata or StateCode.Seeding;
        /* The result of a search says it already */
        if (!isActive || t.PeerSearch == PeerSearch.PeersFound) return amount;
        /* Not torn apart at the end of a line */
        string peers = Format.Count(t.Peers, "peer", "peers").Replace(' ', '\u00A0');
        return amount == "" ? peers : $"{amount}, {peers}";
    }

    private static string Amount(TorrentInfo t)
    {
        if (t.TotalBytes <= 0) return "";
        string numbers = $"{Format.Size(t.IsFinished ? t.TotalBytes : t.ReceivedBytes)} of {Format.Size(t.TotalBytes)}";
        if (t.State != StateCode.Downloading || t.Stalled || t.Eta <= 0 || t.Eta >= TorrentInfo.MaxEta) return numbers;
        long h = t.Eta / 3600, m = t.Eta / 60 % 60, s = t.Eta % 60;
        return $"{numbers}, {(h > 0 ? $"{h}h {m}m {s}s" : m > 0 ? $"{m}m {s}s" : $"{s}s")} left";
    }

    public static bool IsPaused(TorrentInfo t) => t.State is StateCode.Paused or StateCode.Finished;
}
