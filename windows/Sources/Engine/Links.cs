using System;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text.RegularExpressions;
using System.Threading.Tasks;

namespace GreenRoom.Engine;

/// What can be typed, pasted or opened
public sealed record Link(bool IsMagnet, string Address)
{
    private static bool IsHash(string text) => Regex.IsMatch(text, @"\A[0-9a-fA-F]{5,40}\z");

    /// Null if it can't be a link. A bare hash becomes a magnet link
    public static Link? Parse(string text)
    {
        string link = text.Trim();
        if (link == "") return null;
        if (IsHash(link)) return new(true, "magnet:?xt=urn:btih:" + link);
        if (link.StartsWith("magnet:", StringComparison.OrdinalIgnoreCase)) return new(true, link);
        return WebAddress(link) is { } url ? new(false, url) : null;
    }

    /// If the clipboard contains something like this, the dialog is filled in already
    public static bool IsLikely(string text)
    {
        string link = text.Trim().ToLowerInvariant();
        return link.StartsWith("magnet:") || link.StartsWith("http://") || link.StartsWith("https://") || IsHash(link);
    }

    /// "example.org/file.torrent" is meant to be a web link too
    internal static string? WebAddress(string text)
    {
        string url = text.StartsWith("//") ? "http:" + text : text.Contains("://") ? text : "http://" + text;
        return !url.Any(char.IsWhiteSpace) && Uri.TryCreate(url, UriKind.Absolute, out var u) && u.Host != ""
            && u.Scheme is "http" or "https" ? url : null;
    }

    /// For a new torrent. Null if it isn't valid
    public static string? TrackerAddress(string text)
    {
        string url = text.Trim();
        if (!url.Contains("://")) url = "http://" + url;
        return Uri.TryCreate(url, UriKind.Absolute, out var u) && u.Host != ""
            && Regex.IsMatch(url, @"\A(https?|udp)://[-a-zA-Z0-9+&@#/%?=~_|!:,.;\[\]]*[-a-zA-Z0-9+&@#/%=~_|]\z") ? url : null;
    }
}

/// Downloads a .torrent file. Links come from anywhere, so they must not lead to devices in the own network
internal static class LinkFetcher
{
    private const int MaxRedirects = 5, Timeout = 30_000 /* ms */, MaxTime = 120 /* s */;

    /// Answers on any thread, with null if it didn't work
    public static void Fetch(string link, Action<byte[]?> answer) => Task.Run(() =>
    {
        byte[]? data = null;
        try { data = Load(new Uri(link)); }
        catch (Exception e) { Log.Error($"Link: {e.Message}"); }
        answer(data);
    });

    private static byte[] Load(Uri url)
    {
        double end = Clock.Now + MaxTime;
        for (int i = 0; i <= MaxRedirects; i++)
        {
            /* Every redirect is checked like the link itself */
            if (!IsAllowed(url)) throw new IOException("not allowed");
            var request = WebRequest.CreateHttp(url);
            request.AllowAutoRedirect = false;
            request.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;
            request.UserAgent = $"{App.Name}/{App.Version}";
            request.Timeout = request.ReadWriteTimeout = Timeout;
            using var response = (HttpWebResponse)request.GetResponse();
            int code = (int)response.StatusCode;
            if (code is >= 300 and < 400 && response.Headers["Location"] is { } next)
            {
                url = new Uri(url, next);
                continue;
            }
            if (code != 200) throw new IOException($"answer {code}");
            using var stream = response.GetResponseStream();
            var data = new MemoryStream();
            var part = new byte[65536];
            int n;
            /* If it is too long, it's something else, and that is what the message says */
            while (data.Length <= App.MaxTorrentFileSize && (n = stream.Read(part, 0, part.Length)) > 0)
            {
                data.Write(part, 0, n);
                if (Clock.Now > end) throw new IOException("too slow");
            }
            return data.ToArray();
        }
        throw new IOException("too many redirects");
    }

    internal static bool IsAllowed(Uri url)
    {
        if (url.Scheme is not ("http" or "https") || url.Host == "") return false;
        try
        {
            var addresses = Dns.GetHostAddresses(url.DnsSafeHost);
            return addresses.Length > 0 && addresses.All(IsPublic);
        }
        catch (Exception e) when (e is SocketException or ArgumentException) { return false; }
    }

    internal static bool IsPublic(IPAddress address)
    {
        var b = address.GetAddressBytes();
        if (address.AddressFamily == AddressFamily.InterNetwork)
            return !(b[0] is 0 or 10 or 127 or >= 224 || (b[0] == 169 && b[1] == 254) || (b[0] == 192 && b[1] == 168)
                || (b[0] == 192 && b[1] == 0 && b[2] == 0) || (b[0] == 172 && b[1] is >= 16 and <= 31)
                || (b[0] == 100 && b[1] is >= 64 and <= 127) || (b[0] == 198 && b[1] is 18 or 19));
        /* An IPv4 address in the form of an IPv6 address */
        if (address.IsIPv4MappedToIPv6) return IsPublic(address.MapToIPv4());
        if (b.Take(15).All(x => x == 0)) return false; /* :: and ::1 */
        if (b[0] == 0xff || (b[0] == 0xfe && (b[1] & 0x80) != 0)) return false;
        return (b[0] & 0xfe) != 0xfc;
    }
}
