using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.Serialization.Json;
using System.Text;

namespace GreenRoom.Engine;

/// The settings, with the defaults of the Android app. A change is saved and reported at once
public sealed class Settings
{
    public enum Key
    {
        UiMode, TileSize, RefreshInterval, ShowTotalSpeeds,
        MaxDownloadSpeed, MaxUploadSpeed,
        UseRandomPort, FixedPort, RequireEncryption, StallRecovery,
        DownloadFolder, TorrentFilesFolder,
        FinishedSound, RemoveWhenSeeding, ShutdownWhenComplete,
        KeepAwake,
        /* Not on the settings page */
        DetailsShown, AskedForLinks, Window
    }

    public enum Mode { Auto, Light, Dark }
    public enum Tile { Full, Half, Compact }
    public static readonly int[] RefreshIntervals = { 1000, 2000, 3000, 5000, 10000 };

    private readonly string file;
    private readonly object gate = new();
    private readonly Dictionary<string, string> values = new();
    /// Called on the thread that made the change
    public event Action<Key> Changed = _ => { };

    private static DataContractJsonSerializer Json =>
        new(typeof(Dictionary<string, string>), new DataContractJsonSerializerSettings { UseSimpleDictionaryFormat = true });

    public Settings(string file)
    {
        this.file = file;
        if (Files.TryRead(file) is not { } data) return;
        try { values = (Dictionary<string, string>)Json.ReadObject(new MemoryStream(data)); }
        catch (Exception e) { Log.Error($"The settings can't be read: {e.Message}"); }
    }

    private string? Get(Key key) { lock (gate) return values.TryGetValue(key.ToString(), out var v) ? v : null; }

    private int Get(Key key, int standard) =>
        int.TryParse(Get(key), NumberStyles.Integer, CultureInfo.InvariantCulture, out int v) ? v : standard;

    private bool Get(Key key, bool standard) => bool.TryParse(Get(key), out bool v) ? v : standard;

    private T Get<T>(Key key, T standard) where T : struct => Enum.TryParse(Get(key), out T v) && Enum.IsDefined(typeof(T), v) ? v : standard;

    private void Set(Key key, object value)
    {
        string text = Convert.ToString(value, CultureInfo.InvariantCulture);
        lock (gate)
        {
            if (values.TryGetValue(key.ToString(), out var old) && old == text) return;
            values[key.ToString()] = text;
            try
            {
                using var stream = new MemoryStream();
                using (var writer = JsonReaderWriterFactory.CreateJsonWriter(stream, Encoding.UTF8, false, true)) Json.WriteObject(writer, values);
                Files.WriteAtomically(file, stream.ToArray());
            }
            catch (Exception e) { Log.Error($"Settings not saved: {e.Message}"); }
        }
        Changed(key);
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern int SHGetKnownFolderPath([MarshalAs(UnmanagedType.LPStruct)] Guid id, uint flags, IntPtr token, out IntPtr path);

    /// The user can have moved it
    private static readonly Lazy<string> Downloads = new(() =>
    {
        if (SHGetKnownFolderPath(new Guid("374DE290-123F-4565-9164-39C4925E467B"), 0, IntPtr.Zero, out var p) == 0)
        {
            try { return Marshal.PtrToStringUni(p)!; } finally { Marshal.FreeCoTaskMem(p); }
        }
        return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
    });

    public Mode UiMode { get => Get(Key.UiMode, Mode.Dark); set => Set(Key.UiMode, value); }
    public Tile TileSize { get => Get(Key.TileSize, Tile.Full); set => Set(Key.TileSize, value); }
    /// Milliseconds
    public int RefreshInterval { get => Math.Max(250, Get(Key.RefreshInterval, 2000)); set => Set(Key.RefreshInterval, value); }
    public bool ShowTotalSpeeds { get => Get(Key.ShowTotalSpeeds, true); set => Set(Key.ShowTotalSpeeds, value); }
    /// Bytes per second, 0 is unlimited. Speeds are shown in decimal units, so the limits use them too
    public int MaxDownloadSpeed { get => Get(Key.MaxDownloadSpeed, 0); set => Set(Key.MaxDownloadSpeed, value); }
    public int MaxUploadSpeed { get => Get(Key.MaxUploadSpeed, 25_000); set => Set(Key.MaxUploadSpeed, value); }
    public bool UseRandomPort { get => Get(Key.UseRandomPort, true); set => Set(Key.UseRandomPort, value); }
    /// 0 if none has been kept yet
    public int FixedPort { get => Get(Key.FixedPort, 0); set => Set(Key.FixedPort, value); }
    public bool RequireEncryption { get => Get(Key.RequireEncryption, false); set => Set(Key.RequireEncryption, value); }
    public bool StallRecovery { get => Get(Key.StallRecovery, true); set => Set(Key.StallRecovery, value); }
    public string DownloadFolder { get => Get(Key.DownloadFolder) ?? Downloads.Value; set => Set(Key.DownloadFolder, value); }
    public string TorrentFilesFolder { get => Get(Key.TorrentFilesFolder) ?? Downloads.Value; set => Set(Key.TorrentFilesFolder, value); }
    public bool FinishedSound { get => Get(Key.FinishedSound, true); set => Set(Key.FinishedSound, value); }
    public bool RemoveWhenSeeding { get => Get(Key.RemoveWhenSeeding, false); set => Set(Key.RemoveWhenSeeding, value); }
    public bool ShutdownWhenComplete { get => Get(Key.ShutdownWhenComplete, false); set => Set(Key.ShutdownWhenComplete, value); }
    public bool KeepAwake { get => Get(Key.KeepAwake, true); set => Set(Key.KeepAwake, value); }
    public bool DetailsShown { get => Get(Key.DetailsShown, false); set => Set(Key.DetailsShown, value); }
    public bool AskedForLinks { get => Get(Key.AskedForLinks, false); set => Set(Key.AskedForLinks, value); }
    /// Place and size of the window
    public string Window { get => Get(Key.Window) ?? ""; set => Set(Key.Window, value); }
}
