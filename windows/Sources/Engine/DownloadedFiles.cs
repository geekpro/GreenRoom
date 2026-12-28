using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;

namespace GreenRoom.Engine;

/// The places of a torrent's files on the disk.
///
/// Windows ignores the case of letters, so the same file can be written in different ways.
/// The key is the path in upper case, the value is the real file.
internal static class DownloadedFiles
{
    /// Windows leaves these behind in folders that somebody looked at
    private static readonly HashSet<string> Leftovers = new(StringComparer.OrdinalIgnoreCase) { "Thumbs.db", "desktop.ini" };

    public static Dictionary<string, string> List(IEnumerable<string> paths, string folder) =>
        List(paths.Select(p => folder.TrimEnd('\\', '/') + "\\" + p));

    public static Dictionary<string, string> List(IEnumerable<string> paths)
    {
        var result = new Dictionary<string, string>();
        foreach (string p in paths)
        {
            string path = p.Replace('/', '\\');
            string key = path.ToUpperInvariant();
            if (!result.ContainsKey(key)) result[key] = path;
        }
        return result;
    }

    /// Also deletes folders of the torrent that became empty, but never the download folder itself
    public static void Delete(Dictionary<string, string> files, string folder)
    {
        foreach (string file in files.Values)
        {
            try { File.Delete(Files.Long(file)); }
            catch (DirectoryNotFoundException) { }
            catch (Exception e) { Log.Error($"Unable to delete a file: {e.Message}"); }
        }
        if (string.IsNullOrEmpty(folder)) return;
        string root = folder.Replace('/', '\\').TrimEnd('\\') + "\\";
        foreach (string file in files.Values)
        {
            string? directory = Parent(file);
            while (directory != null && directory.StartsWith(root, StringComparison.OrdinalIgnoreCase) && directory.Length > root.Length)
            {
                try
                {
                    var left = Directory.GetFileSystemEntries(Files.Long(directory));
                    if (left.Any(l => !Leftovers.Contains(l.Substring(l.LastIndexOf('\\') + 1)))) break;
                    foreach (string l in left)
                    {
                        File.SetAttributes(l, FileAttributes.Normal);
                        File.Delete(l);
                    }
                    /* Only deletes empty folders */
                    Directory.Delete(Files.Long(directory), false);
                }
                catch (DirectoryNotFoundException) { /* Gone already, but perhaps not the one above it */ }
                catch (Exception) { break; }
                directory = Parent(directory);
            }
        }
    }

    private static string? Parent(string path) => path.LastIndexOf('\\') is > 0 and var i ? path.Substring(0, i) : null;
}
