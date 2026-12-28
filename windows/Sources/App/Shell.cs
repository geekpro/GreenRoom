using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using GreenRoom.Engine;
using Microsoft.Win32;

namespace GreenRoom.UI;

/// What the app wants from Windows itself
internal static class Shell
{
    public static bool Open(string fileOrLink)
    {
        try { Process.Start(new ProcessStartInfo(fileOrLink) { UseShellExecute = true }); return true; }
        catch (Exception e) when (e is System.ComponentModel.Win32Exception or FileNotFoundException or InvalidOperationException) { return false; }
    }

    /* The clipboard. Another program can be using it at the same moment */

    public static void Copy(string text)
    {
        for (int i = 0; i < 5; i++)
            try { System.Windows.Clipboard.SetDataObject(text, true); return; }
            catch (ExternalException) { Thread.Sleep(20); }
    }

    public static string Clipboard()
    {
        try { return System.Windows.Clipboard.ContainsText() ? System.Windows.Clipboard.GetText() : ""; }
        catch (ExternalException) { return ""; }
    }

    /* Folders */

    public static bool CanWrite(string folder)
    {
        string file = Path.Combine(folder, $".greenroom-{Guid.NewGuid():N}");
        try
        {
            using (new FileStream(file, FileMode.CreateNew, FileAccess.Write, FileShare.None, 1, FileOptions.DeleteOnClose)) { }
            return true;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException) { return false; }
    }

    [ComImport, Guid("DC1C5A9C-E88A-4dde-A5A1-60F82A20AEF7")] private class FileOpenDialog { }

    [ComImport, Guid("42f85136-db7e-439c-85f1-e4075d135fc8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IFileDialog
    {
        [PreserveSig] int Show(IntPtr owner);
        void SetFileTypes(uint count, IntPtr types);
        void SetFileTypeIndex(uint index);
        void GetFileTypeIndex(out uint index);
        void Advise(IntPtr events, out uint cookie);
        void Unadvise(uint cookie);
        void SetOptions(uint options);
        void GetOptions(out uint options);
        void SetDefaultFolder(IShellItem item);
        void SetFolder(IShellItem item);
        void GetFolder(out IShellItem item);
        void GetCurrentSelection(out IShellItem item);
        void SetFileName([MarshalAs(UnmanagedType.LPWStr)] string name);
        void GetFileName([MarshalAs(UnmanagedType.LPWStr)] out string name);
        void SetTitle([MarshalAs(UnmanagedType.LPWStr)] string title);
        void SetOkButtonLabel([MarshalAs(UnmanagedType.LPWStr)] string text);
        void SetFileNameLabel([MarshalAs(UnmanagedType.LPWStr)] string label);
        void GetResult(out IShellItem item);
    }

    [ComImport, Guid("43826d1e-e718-42ee-bc55-a1e261c37bfe"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IShellItem
    {
        void BindToHandler(IntPtr context, ref Guid handler, ref Guid id, out IntPtr result);
        void GetParent(out IShellItem parent);
        void GetDisplayName(uint kind, [MarshalAs(UnmanagedType.LPWStr)] out string name);
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, PreserveSig = false)]
    private static extern void SHCreateItemFromParsingName(string path, IntPtr context, ref Guid id, out IShellItem item);

    /// The usual dialog of Windows. .NET Framework only has the old one with the tree
    public static string? PickFolder(Window window, string title, string? current)
    {
        const uint pickFolders = 0x20, fileSystemOnly = 0x40, pathName = 0x80058000;
        var dialog = (IFileDialog)new FileOpenDialog();
        dialog.GetOptions(out uint options);
        dialog.SetOptions(options | pickFolders | fileSystemOnly);
        dialog.SetTitle(title);
        if (current != null && Directory.Exists(current))
        {
            try
            {
                var id = typeof(IShellItem).GUID;
                SHCreateItemFromParsingName(current, IntPtr.Zero, ref id, out var item);
                dialog.SetFolder(item);
            }
            catch (Exception e) when (e is COMException or FileNotFoundException) { }
        }
        if (dialog.Show(new WindowInteropHelper(window).Handle) != 0) return null;
        dialog.GetResult(out var chosen);
        chosen.GetDisplayName(pathName, out string path);
        return path;
    }

    /* The frame of the window */

    [DllImport("dwmapi.dll")] private static extern int DwmSetWindowAttribute(IntPtr window, int attribute, ref int value, int size);

    /// In the colors of the bar. Before Windows 11 it is only dark or light
    public static void ColorFrame(Window window)
    {
        var handle = new WindowInteropHelper(window).Handle;
        if (handle == IntPtr.Zero) return;
        void Set(int attribute, int value) => DwmSetWindowAttribute(handle, attribute, ref value, 4);
        static int Bgr(Color c) => c.R | c.G << 8 | c.B << 16;
        Set(20, Theme.IsDark ? 1 : 0);
        Set(35, Bgr(Theme.Bar.Color));
        Set(36, Bgr(Theme.Text.Color));
    }

    /// "Apps use light theme" in the settings of Windows
    public static bool IsSystemDark =>
        Registry.GetValue(@"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize", "AppsUseLightTheme", 1) is 0;

    /* The default app for torrents */

    public const string LinkId = "GreenRoom.Magnet", FileId = "GreenRoom.Torrent";

    /// The setup has told Windows what GreenRoom can open. Without it there is nothing to choose
    public static bool IsRegistered => Registry.LocalMachine.OpenSubKey(@"Software\RegisteredApplications")?.GetValue(App.Name) != null;

    [DllImport("shlwapi.dll", CharSet = CharSet.Unicode)]
    private static extern int AssocQueryString(int flags, int what, string kind, string? extra, StringBuilder result, ref int size);

    private static bool Opens(string kind)
    {
        const int progId = 20, isProtocol = 0x1000;
        var result = new StringBuilder(260);
        int size = result.Capacity;
        return AssocQueryString(kind[0] == '.' ? 0 : isProtocol, progId, kind, null, result, ref size) == 0 && result.ToString().StartsWith("GreenRoom.");
    }

    public static bool IsDefault => Opens("magnet") && Opens(".torrent");

    /// Windows lets only the user decide, on this page
    public static void ShowDefaultApps() => Open("ms-settings:defaultapps?registeredAppMachine=" + App.Name);
}

/// Keeps the PC awake while data is transferred. The display may still go to sleep
internal sealed class KeepAwake
{
    [DllImport("kernel32.dll")] private static extern uint SetThreadExecutionState(uint state);
    [DllImport("kernel32.dll")] private static extern bool SetProcessInformation(IntPtr process, int what, ref Throttling value, int size);
    [DllImport("kernel32.dll")] private static extern IntPtr GetCurrentProcess();
    [StructLayout(LayoutKind.Sequential)] private struct Throttling { public uint Version, Control, State; }

    /// Short breaks don't matter
    private const double Rest = 60;
    private readonly Settings settings;
    private double lastTransfer = double.NegativeInfinity;
    private bool isOn;

    public KeepAwake(Settings settings)
    {
        this.settings = settings;
        /* Windows slows down apps whose windows can't be seen. Not this one: downloads continue at full speed */
        var never = new Throttling { Version = 1, Control = 1 | 4, State = 0 };
        SetProcessInformation(GetCurrentProcess(), 4, ref never, Marshal.SizeOf(never));
    }

    private static bool IsTransferring(TorrentInfo t) => t.State is StateCode.Downloading or StateCode.DownloadingMetadata or StateCode.Checking
        || (t.State == StateCode.Seeding && (t.Peers > 0 || t.UploadSpeed > 0));

    public void Update(TorrentInfo[] torrents)
    {
        if (torrents.Any(IsTransferring)) lastTransfer = Clock.Now;
        Set(settings.KeepAwake && Clock.Now - lastTransfer < Rest);
    }

    public void Stop() => Set(false);

    /// It belongs to the thread, so always call it from the window's
    private void Set(bool on)
    {
        if (on == isOn) return;
        isOn = on;
        SetThreadExecutionState(0x80000000 | (on ? 1u : 0));
    }
}

/// Only one GreenRoom runs at a time. A second one hands over its links and files, and ends
internal sealed class OnlyOne : IDisposable
{
    [DllImport("user32.dll")] private static extern bool AllowSetForegroundWindow(int process);
    private const int WaitForEnd = 20_000;
    private readonly Mutex mutex;
    private readonly string pipe;
    private volatile bool isQuitting;
    private bool isMine;

    public OnlyOne(string name)
    {
        pipe = $"{name}-{Process.GetCurrentProcess().SessionId}-{Environment.UserName}";
        mutex = new Mutex(false, @"Local\" + name);
    }

    private bool Take(int milliseconds)
    {
        try { isMine = mutex.WaitOne(milliseconds); } catch (AbandonedMutexException) { isMine = true; }
        return isMine;
    }

    /// False: another one took everything over
    public bool Start(string[] items)
    {
        if (Take(0)) return true;
        for (int i = 0; i < 20; i++)
        {
            try
            {
                using var client = new System.IO.Pipes.NamedPipeClientStream(".", pipe, System.IO.Pipes.PipeDirection.InOut);
                client.Connect(1000);
                using var reader = new StreamReader(client, new UTF8Encoding(false));
                using var writer = new StreamWriter(client, new UTF8Encoding(false)) { AutoFlush = true };
                string first = reader.ReadLine() ?? "";
                /* It is still saving. This one starts as soon as that is done */
                if (first == "quitting") return Take(WaitForEnd);
                if (int.TryParse(first, out int process)) AllowSetForegroundWindow(process);
                foreach (string item in items) writer.WriteLine(item);
                writer.WriteLine();
                if (reader.ReadLine() == "ok") return false;
            }
            catch (Exception e) when (e is IOException or TimeoutException or UnauthorizedAccessException) { }
            if (Take(200)) return true;
        }
        return false;
    }

    /// Called on any thread with the links and files of another start
    public void Listen(Action<string[]> open)
    {
        var thread = new Thread(() =>
        {
            while (true)
            {
                try
                {
                    using var server = new System.IO.Pipes.NamedPipeServerStream(pipe, System.IO.Pipes.PipeDirection.InOut, 4);
                    server.WaitForConnection();
                    using var reader = new StreamReader(server, new UTF8Encoding(false));
                    using var writer = new StreamWriter(server, new UTF8Encoding(false)) { AutoFlush = true };
                    if (isQuitting) { writer.WriteLine("quitting"); server.WaitForPipeDrain(); continue; }
                    writer.WriteLine(Process.GetCurrentProcess().Id);
                    var items = new List<string>();
                    while (reader.ReadLine() is { Length: > 0 } line) items.Add(line);
                    open(items.ToArray());
                    writer.WriteLine("ok");
                    server.WaitForPipeDrain();
                }
                catch (Exception e) when (e is IOException or ObjectDisposedException or UnauthorizedAccessException) { Thread.Sleep(50); }
            }
        }) { IsBackground = true, Name = "Second start" };
        thread.Start();
    }

    public void Quitting() => isQuitting = true;

    public void Dispose()
    {
        if (isMine) mutex.ReleaseMutex();
        isMine = false;
        mutex.Dispose();
    }
}
