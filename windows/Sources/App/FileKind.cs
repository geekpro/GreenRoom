using System;
using System.IO;
using System.Linq;
using Microsoft.Win32;

namespace GreenRoom.UI;

internal static class FileKind
{
    /// Not known to every PC
    private static readonly string[] media =
        ("mkv webm ogg ogv oga opus wmv wma flv rmvb rm vob divx ape mka ts m2ts mp4 m4v mov avi mpg mpeg 3gp mp3 m4a aac flac wav aiff aif alac mts").Split(' ');

    public static bool IsMedia(string name)
    {
        string ending = Path.GetExtension(name).TrimStart('.').ToLowerInvariant();
        if (ending == "" || media.Contains(ending)) return ending != "";
        try
        {
            using var key = Registry.ClassesRoot.OpenSubKey("." + ending);
            return key?.GetValue("PerceivedType") is "audio" or "video";
        }
        catch (Exception e) when (e is IOException or System.Security.SecurityException or UnauthorizedAccessException) { return false; }
    }

    /// What isn't downloaded yet reads as zeros. No video or audio file begins with that many
    public static bool HasStart(string file)
    {
        try
        {
            using var f = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            var start = new byte[64];
            return f.Read(start, 0, 64) > 0 && start.Any(b => b != 0);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { return false; }
    }
}
