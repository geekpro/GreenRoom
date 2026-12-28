using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using GreenRoom.Engine;

namespace GreenRoom.UI;

/// All settings on one page. A change works at once
internal sealed class SettingsPage : ScrollingPage
{
    private readonly MainView main;
    private readonly List<Action> refreshers = new();
    private bool isFirstInGroup;

    public SettingsPage(TorrentEngine engine, MainView main) : base(24, 0, 720)
    {
        this.main = main;
        var s = engine.Settings;

        Group("Appearance");
        Choice("UI mode", new[] { "Auto", "Light", "Dark" }, new[] { Settings.Mode.Auto, Settings.Mode.Light, Settings.Mode.Dark }, () => s.UiMode, v => s.UiMode = v);
        Choice("Torrent list tile size", new[] { "Full", "Half", "Compact" }, new[] { Settings.Tile.Full, Settings.Tile.Half, Settings.Tile.Compact },
            () => s.TileSize, v => s.TileSize = v);
        Choice("Update numbers every", new[] { "1 second", "2 seconds", "3 seconds", "5 seconds", "10 seconds" }, Settings.RefreshIntervals,
            () => s.RefreshInterval, v => s.RefreshInterval = v);
        Toggle("Show total torrent speeds in the top bar", null, () => s.ShowTotalSpeeds, v => s.ShowTotalSpeeds = v);

        Group("Speed");
        Speed("Maximum download speed", () => s.MaxDownloadSpeed, v => s.MaxDownloadSpeed = v);
        Speed("Maximum upload speed", () => s.MaxUploadSpeed, v => s.MaxUploadSpeed = v);

        Group("Connection");
        Toggle("Random listening port on every start", () =>
        {
            int port = engine.SessionStats.Port;
            return port > 0 ? $"Current port: {port} (TCP and UDP)" : "Current port: not connected";
        }, () => s.UseRandomPort, v => s.UseRandomPort = v);
        Toggle("Require encryption", () => s.RequireEncryption ? "Unencrypted peers are refused, which can mean fewer peers" : "Encrypted connections are tried first",
            () => s.RequireEncryption, v => s.RequireEncryption = v);
        Toggle("Restart stalled downloads automatically", () => "Asks for new peers after 3 minutes without progress, and reconnects when the network comes back",
            () => s.StallRecovery, v => s.StallRecovery = v);

        Group("Folders");
        Folder("Downloaded files", () => s.DownloadFolder, v => s.DownloadFolder = v);
        Folder("Saved .torrent files", () => s.TorrentFilesFolder, v => s.TorrentFilesFolder = v);

        Group("When downloads finish");
        Toggle("Play a sound when a download completes", () => "The notification appears either way", () => s.FinishedSound, v => s.FinishedSound = v);
        Toggle("Remove from list when seeding begins", () => "Stops seeding and keeps the files", () => s.RemoveWhenSeeding, v => s.RemoveWhenSeeding = v);
        Toggle("Shut down when all active downloads complete", () => "Quits GreenRoom, not the PC. Paused torrents don't count",
            () => s.ShutdownWhenComplete, v => s.ShutdownWhenComplete = v);

        Group("Power");
        Toggle("Keep CPU and Wi-Fi awake while transferring", () => "The PC doesn't go to sleep by itself. The display still can",
            () => s.KeepAwake, v => s.KeepAwake = v);
        Refresh();
    }

    /// Also shows the present port, which is known only some time after the start
    public void Refresh() { foreach (var r in refreshers) r(); }

    private void Group(string title)
    {
        Add(Ui.Text(title, 14, Theme.Primary, bold: true), 28);
        isFirstInGroup = true;
    }

    private void Row(string title, Func<string>? summary, FrameworkElement control)
    {
        if (!isFirstInGroup) Add(Ui.Line());
        isFirstInGroup = false;
        var texts = Ui.Column(2, Ui.Text(title, 16, null, 0));
        if (summary != null)
        {
            var label = Ui.Text("", 14, Theme.SecondaryText, 0);
            label.Margin = new(0, 2, 0, 0);
            texts.Children.Add(label);
            refreshers.Add(() => label.Set(summary()));
        }
        var row = Ui.Between(texts, control);
        texts.Margin = new(0, 12, 0, 12);
        row.MinHeight = 64;
        Add(row);
    }

    private void Toggle(string title, Func<string>? summary, Func<bool> get, Action<bool> set)
    {
        var control = new Switch(title) { OnChange = v => { set(v); Refresh(); } };
        refreshers.Add(() => control.IsOn = get());
        Row(title, summary, control);
    }

    private void Choice<T>(string title, string[] names, T[] values, Func<T> get, Action<T> set)
    {
        var button = new TextButton("", TextButton.Look.Outlined);
        refreshers.Add(() =>
        {
            int i = Array.IndexOf(values, get());
            button.Text = i < 0 ? "" : names[i];
            AutomationProperties.SetName(button, $"{title}: {button.Text}");
        });
        button.Run = () => Menu.Open(button, true, false, names.Select((name, i) =>
            (object)Menu.Item(name, () => { set(values[i]); Refresh(); }, true, Equals(values[i], get()))).ToArray());
        Row(title, null, button);
    }

    private void Speed(string title, Func<int> get, Action<int> set)
    {
        var button = new TextButton("", TextButton.Look.Outlined);
        refreshers.Add(() =>
        {
            button.Text = get() <= 0 ? "Unlimited" : $"{get() / 1000} kB/s";
            AutomationProperties.SetName(button, $"{title}: {button.Text}");
        });
        button.Run = () =>
        {
            var field = new Field(null, "In kB/s. Leave empty or type 0 for no limit.") { Text = get() <= 0 ? "" : $"{get() / 1000}" };
            field.OnChange = () =>
            {
                string digits = new(field.Text.Where(c => c is >= '0' and <= '9').Take(7).ToArray());
                if (digits == field.Text) return;
                field.Text = digits;
                field.Input.CaretIndex = digits.Length;
            };
            main.Show(new Dialog(title, new UIElement[] { field }, "OK", () =>
            {
                set(Math.Min(int.TryParse(field.Text, out int v) ? v : 0, 2_000_000) * 1000);
                Refresh();
                return true;
            }, first: field.Input));
        };
        Row(title, null, button);
    }

    private void Folder(string title, Func<string> get, Action<string> set)
    {
        var button = new TextButton("Choose a folder", TextButton.Look.Outlined, () => main.ChooseFolder(title, get(), v => { set(v); Refresh(); }));
        AutomationProperties.SetName(button, $"Choose a folder: {title}");
        Row(title, get, button);
    }
}
