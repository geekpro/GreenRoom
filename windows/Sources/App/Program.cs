using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Threading;
using GreenRoom.Engine;
using Microsoft.Win32;

namespace GreenRoom.UI;

internal static class Program
{
    [STAThread]
    private static int Main(string[] args)
    {
        /* For tests: GreenRoom --data-dir FOLDER keeps everything there and leaves the real list alone. It talks only
           to peers on this PC, so no test can reach the internet by accident */
        int at = Array.IndexOf(args, "--data-dir");
        string? testFolder = at >= 0 && at + 1 < args.Length ? args[at + 1] : null;
        if (testFolder != null) args = args.Where((_, i) => i != at && i != at + 1).ToArray();
        using var only = new OnlyOne("GreenRoom" + (testFolder == null ? "" : "-" + Path.GetFullPath(testFolder).GetHashCode().ToString("x")));
        if (!only.Start(args)) return 0;
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        app.Resources = (ResourceDictionary)Application.LoadComponent(new Uri("/GreenRoom;component/Sources/App/Styles.xaml", UriKind.Relative));
        new MainWindow(app, testFolder, args, only);
        return app.Run();
    }
}

internal sealed class MainWindow : Window
{
    [DllImport("user32.dll")] private static extern IntPtr RegisterSuspendResumeNotification(IntPtr window, int flags);

    /// If the engine doesn't answer anymore, quitting still works. Windows itself waits only 5 seconds when it shuts down
    private const double MaxStopTime = 10, MaxStopTimeAtEnd = 4;
    private readonly Application app;
    private readonly TorrentEngine engine;
    /// With a data folder of its own. Only for tests
    private readonly bool isTest;
    private readonly MainView main;
    private readonly KeepAwake power;
    private readonly Notifier notifier;
    private readonly OnlyOne only;
    private bool isQuitting;

    public MainWindow(Application app, string? testFolder, string[] items, OnlyOne only)
    {
        this.app = app;
        this.only = only;
        isTest = testFolder != null;
        if (testFolder != null)
        {
            Directory.CreateDirectory(testFolder);
            Trace.Listeners.Add(new TextWriterTraceListener(Path.Combine(testFolder, "log.txt")));
            Trace.AutoFlush = true;
        }
        engine = new(testFolder == null ? Places.Standard : new Places(testFolder), a => Dispatcher.BeginInvoke(a), !isTest ? null : new()
        {
            ["allow_multiple_connections_per_ip"] = true, ["enable_dht"] = false, ["enable_lsd"] = false, ["enable_upnp"] = false,
            ["enable_natpmp"] = false, ["listen_interfaces"] = $"127.0.0.1:{SessionSettings.RandomPort()}"
        }, isTest);
        app.DispatcherUnhandledException += (_, e) =>
        {
            /* Downloads go on, whatever happened to the window */
            Log.Error($"{e.Exception}");
            e.Handled = true;
        };
        power = new(engine.Settings);
        notifier = new(engine);
        Title = App.Name;
        FontFamily = Theme.Font;
        UseLayoutRounding = true;
        Background = Theme.Background;
        MinWidth = 396;
        MinHeight = 460;
        using (var icon = typeof(Program).Assembly.GetManifestResourceStream("GreenRoom.ico"))
            if (icon != null) Icon = System.Windows.Media.Imaging.BitmapFrame.Create(icon, System.Windows.Media.Imaging.BitmapCreateOptions.None, System.Windows.Media.Imaging.BitmapCacheOption.OnLoad);
        ApplyMode();
        RestorePlace();
        main = new(engine, this) { OnQuit = Close };
        Content = main;
        app.MainWindow = this;

        notifier.OnOpen = id => Dispatcher.BeginInvoke(new Action(() =>
        {
            if (isQuitting) return;
            ToFront();
            if (id != null) main.OpenTorrent(id);
        }));
        engine.OnList = list =>
        {
            if (isQuitting) return;
            main.Update(list);
            power.Update(list);
        };
        engine.OnEvent = e => { if (!isQuitting) notifier.Handle(e); };
        engine.OnFinished = notifier.Finished;
        engine.OnAllCompleted = Close;
        engine.Settings.Changed += key => { if (key == Settings.Key.UiMode) Dispatcher.BeginInvoke(new Action(ApplyMode)); };
        SystemEvents.UserPreferenceChanged += PreferenceChanged;
        app.SessionEnding += (_, _) => QuitNow();
        PreviewKeyDown += (_, e) => { if (e.Key == Key.Escape && main.GoBack()) e.Handled = true; };
        AllowDrop = true;
        DragOver += (_, e) => { e.Effects = Dropped(e.Data).Length > 0 ? DragDropEffects.Copy : DragDropEffects.None; e.Handled = true; };
        Drop += (_, e) => { foreach (string item in Dropped(e.Data)) main.Open(item); };
        SourceInitialized += (_, _) =>
        {
            Shell.ColorFrame(this);
            var source = (HwndSource)PresentationSource.FromVisual(this)!;
            source.AddHook(Message);
            /* PCs that stay half awake tell it only to those who ask */
            RegisterSuspendResumeNotification(source.Handle, 0);
        };
        Loaded += (_, _) =>
        {
            main.RestorePane();
            if (!isTest) AskAtFirstStart();
        };
        only.Listen(more => Dispatcher.BeginInvoke(new Action(() =>
        {
            if (isQuitting) return;
            ToFront();
            foreach (string item in more) main.Open(item);
        })));
        engine.Start();
        Show();
        foreach (string item in items) main.Open(item);
    }

    /// Torrent files, magnet links and links to torrent files
    private static string[] Dropped(IDataObject data)
    {
        if (data.GetData(DataFormats.FileDrop) is string[] files) return files.Where(f => f.EndsWith(".torrent", StringComparison.OrdinalIgnoreCase)).ToArray();
        return data.GetData(DataFormats.UnicodeText) is string text && Link.IsLikely(text) ? new[] { text.Trim() } : Array.Empty<string>();
    }

    private IntPtr Message(IntPtr window, int message, IntPtr w, IntPtr l, ref bool handled)
    {
        const int power = 0x218, resumedAlone = 0x12, resumed = 7;
        if (message == power && (int)w is resumedAlone or resumed) engine.Wake();
        return IntPtr.Zero;
    }

    private void ToFront()
    {
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
    }

    /* Colors */

    private void ApplyMode()
    {
        Theme.Set(engine.Settings.UiMode == Settings.Mode.Dark || (engine.Settings.UiMode == Settings.Mode.Auto && Shell.IsSystemDark));
        Shell.ColorFrame(this);
    }

    private void PreferenceChanged(object sender, UserPreferenceChangedEventArgs e)
    {
        if (e.Category == UserPreferenceCategory.General) Dispatcher.BeginInvoke(new Action(ApplyMode));
    }

    /* Size and place */

    private void RestorePlace()
    {
        var area = SystemParameters.WorkArea;
        Width = Math.Min(1116, area.Width);
        Height = Math.Min(760, area.Height);
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        var v = engine.Settings.Window.Split(' ').Select(p => double.TryParse(p, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out double d) ? d : double.NaN).ToArray();
        if (v.Length != 5 || v.Any(double.IsNaN) || v[2] < MinWidth || v[3] < MinHeight) return;
        /* A screen can be gone. The title has to stay reachable */
        var all = new Rect(SystemParameters.VirtualScreenLeft, SystemParameters.VirtualScreenTop, SystemParameters.VirtualScreenWidth, SystemParameters.VirtualScreenHeight);
        if (v[1] < all.Top - 1 || v[1] + 40 > all.Bottom || v[0] + v[2] < all.Left + 100 || v[0] > all.Right - 100) return;
        WindowStartupLocation = WindowStartupLocation.Manual;
        (Left, Top, Width, Height) = (v[0], v[1], v[2], v[3]);
        if (v[4] == 1) WindowState = WindowState.Maximized;
    }

    private void SavePlace()
    {
        var r = RestoreBounds;
        if (r.IsEmpty) return;
        engine.Settings.Window = FormattableString.Invariant($"{r.X:0.##} {r.Y:0.##} {r.Width:0.##} {r.Height:0.##} {(WindowState == WindowState.Maximized ? 1 : 0)}");
    }

    /* The question at the first start */

    private void AskAtFirstStart()
    {
        if (engine.Settings.AskedForLinks || !Shell.IsRegistered || Shell.IsDefault) return;
        main.Show(new Dialog("Open torrents with GreenRoom?", new UIElement[] { Ui.Text(
            "GreenRoom can become the default app for magnet links and .torrent files on this PC. A click on one of them then starts the download here at once.\n\n"
            + "Only Windows itself can change that. If you choose Use GreenRoom, its settings page opens. Click .torrent and MAGNET there and choose GreenRoom for each. "
            + "This window tells you when it's done.\n\nIf you choose Not now, everything stays as it is. The + button adds links and files either way.", 16, null, 0) },
            "Use GreenRoom", () =>
            {
                engine.Settings.AskedForLinks = true;
                Shell.ShowDefaultApps();
                WaitForDefault();
                return true;
            }, "Not now", onCancel: () => engine.Settings.AskedForLinks = true));
    }

    /// Comes back by itself when both are chosen
    private void WaitForDefault()
    {
        double end = Clock.Now + 600;
        var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        timer.Tick += (_, _) =>
        {
            if (Clock.Now > end || isQuitting) { timer.Stop(); return; }
            if (!Shell.IsDefault) return;
            timer.Stop();
            ToFront();
            main.ShowMessage("Magnet links and .torrent files now open with GreenRoom.");
        };
        timer.Start();
    }

    /* Quit */

    /// The X, from every screen. Gone at once. Saving and saying goodbye to the trackers happens behind it
    protected override void OnClosing(CancelEventArgs e)
    {
        base.OnClosing(e);
        e.Cancel = true;
        if (isQuitting) return;
        BeginQuit();
        int isDone = 0;
        void Finish()
        {
            if (Interlocked.Exchange(ref isDone, 1) == 1) return;
            Dispatcher.BeginInvoke(DispatcherPriority.Send, new Action(() => app.Shutdown()));
        }
        engine.Stop(Finish);
        var timer = new Timer(_ => { Log.Error("The engine didn't stop in time"); Finish(); }, null, TimeSpan.FromSeconds(MaxStopTime), Timeout.InfiniteTimeSpan);
        app.Exit += (_, _) => timer.Dispose();
    }

    private void BeginQuit()
    {
        isQuitting = true;
        only.Quitting();
        SavePlace();
        SystemEvents.UserPreferenceChanged -= PreferenceChanged;
        power.Stop();
        Hide();
    }

    /// Windows shuts down or the user signs out
    private void QuitNow()
    {
        if (isQuitting) return;
        BeginQuit();
        using var done = new ManualResetEventSlim();
        engine.Stop(() => { try { done.Set(); } catch (ObjectDisposedException) { } });
        done.Wait(TimeSpan.FromSeconds(MaxStopTimeAtEnd));
        app.Shutdown();
    }
}
