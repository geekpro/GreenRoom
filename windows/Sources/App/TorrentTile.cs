using System;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using GreenRoom.Engine;

namespace GreenRoom.UI;

/// Sizes of the three kinds of tiles
internal sealed class TileMetrics
{
    public readonly double MinHeight, Button, Icon, ButtonGap, ButtonStart, Padding, BarHeight, BarGap, TextGap, NameSize, TextSize, NameHeight, TextHeight;
    public readonly bool IsTonal;
    public readonly int ErrorLines;
    /// The longest texts there are. They decide about one or two lines, never the current numbers
    public readonly double StatusWidth, SpeedsWidth;

    private TileMetrics(double min, double button, double icon, double start, double gap, bool tonal, double padding, double bar, double barGap,
                        double textGap, int errorLines, double name, double text)
    {
        MinHeight = min; Button = button; Icon = icon; ButtonStart = start; ButtonGap = gap; IsTonal = tonal;
        Padding = padding; BarHeight = bar; BarGap = barGap; TextGap = textGap; ErrorLines = errorLines;
        NameSize = name;
        TextSize = text;
        NameHeight = Math.Ceiling(Ui.LineHeight(name));
        TextHeight = Math.Ceiling(Ui.LineHeight(text));
        StatusWidth = Ui.Width("Downloading, 88%, 888.88 GB of 888.88 GB, 8h 88m 88s left, 88 peers", text);
        SpeedsWidth = Ui.Width("↓ 88.8 MB/s   ↑ 888 kB/s", text) + 6;
    }

    private static readonly TileMetrics full = new(96, 44, 24, 0, 12, true, 10, 8, 6, 4, 3, 16, 14);
    private static readonly TileMetrics half = new(48, 36, 22, 0, 12, false, 3, 5, 2, 2, 1, 14, 12);
    private static readonly TileMetrics compact = new(36, 30, 20, 3, 15, false, 2, 4, 1, 1, 1, 13, 11);
    public static TileMetrics Of(Settings.Tile size) => size == Settings.Tile.Full ? full : size == Settings.Tile.Half ? half : compact;

    /// Left of the texts: margin, checkbox, pause button
    public double TextStart => 4 + 48 + ButtonStart + Button + ButtonGap;
    public double TextWidth(double width) => Math.Max(40, width - TextStart - 12);
    public bool IsOneLine(double width) => StatusWidth + SpeedsWidth + 8 <= TextWidth(width);

    public double ErrorHeight(string error, double width) => error == "" ? 0 : ErrorLines == 1 ? TextHeight
        : Math.Min(Math.Ceiling(Ui.Format(error, TextSize, Brushes.Black, false, 1, TextWidth(width) - 1).Height), TextHeight * ErrorLines);

    public double InfoHeight(string error, double width) =>
        NameHeight + BarGap + BarHeight + TextGap + TextHeight * (IsOneLine(width) ? 1 : 2) + ErrorHeight(error, width);

    /// With the line below it
    public double Height(string error, double width) => Math.Max(MinHeight, InfoHeight(error, width) + 2 * Padding) + 1;
}

internal sealed record TileItem(TorrentInfo Torrent, bool IsLast);

internal sealed class TorrentTile : FreeLayout
{
    private readonly Border background = new() { CornerRadius = new(12) }, line = Ui.Line();
    private readonly Box select = new();
    private readonly IconButton pause = new("pause", "Pause");
    private readonly MiddleText name = new(16);
    private readonly SegmentedProgress bar = new();
    /// Status: in one line. State and numbers: in two lines
    private readonly TextBlock status = Ui.Text("", 14, Theme.SecondaryText), state = Ui.Text("", 14, Theme.SecondaryText),
        numbers = Ui.Text("", 14, Theme.SecondaryText), speeds = Ui.Text("", 14, Theme.Primary), error = Ui.Text("", 14, Theme.Error, 0);
    private TileMetrics? metrics;
    private TileTexts? texts;
    private TorrentInfo? torrent;
    public Action<TorrentInfo> OnPause = _ => { };
    public Action<TorrentInfo, bool> OnSelect = (_, _) => { };

    public TorrentTile()
    {
        speeds.TextAlignment = TextAlignment.Right;
        speeds.TextTrimming = TextTrimming.None;
        Add(background, select, pause, name, bar, status, state, numbers, speeds, error, line);
        /* The highlight and the checkbox have nothing to do with each other */
        select.Color = Theme.SecondaryText;
        select.OnChange = isChecked => { if (torrent != null) OnSelect(torrent, isChecked); };
        pause.Run = () => { if (torrent != null) OnPause(torrent); };
    }

    public void Show(TileItem item, TileMetrics m, bool isOpen, bool isChecked)
    {
        var t = item.Torrent;
        if (m != metrics)
        {
            metrics = m;
            name.TextSize = m.NameSize;
            foreach (var label in new[] { status, state, numbers, speeds, error }) label.FontSize = m.TextSize;
            error.TextWrapping = m.ErrorLines == 1 ? TextWrapping.NoWrap : TextWrapping.Wrap;
            pause.IconSize = m.Icon;
            pause.IsTonal = m.IsTonal;
            pause.Width = pause.Height = m.Button;
            InvalidateMeasure();
        }
        torrent = t;
        background.Background = isOpen ? Theme.Highlight : null;
        select.State = isChecked;
        select.Describe($"Select {t.Name}");
        bool isPaused = TileTexts.IsPaused(t);
        pause.Icon = isPaused ? "play_arrow" : "pause";
        pause.Describe(isPaused ? "Resume" : "Pause");
        name.Text = t.Name;
        line.Visibility = item.IsLast ? Visibility.Hidden : Visibility.Visible;
        bar.Set(ModeOf(t), t.TotalBytes <= 0 ? 0 : (double)t.ReceivedBytes / t.TotalBytes);
        var x = new TileTexts(t);
        if (x == texts) return;
        static string Join(string a, string b) => a == "" || b == "" ? a + b : $"{a}, {b}";
        if (x.Error != texts?.Error) InvalidateMeasure();
        texts = x;
        status.Set(Join(Join(x.State, x.Note), x.Numbers));
        state.Set(x.State);
        string second = Join(x.Note, x.Numbers);
        numbers.Set(second == "" ? "" : char.ToUpperInvariant(second[0]) + second.Substring(1));
        speeds.Set(x.Speeds);
        error.Set(x.Error);
        AutomationProperties.SetName(this, $"{t.Name}, {status.Text}, {x.Speeds} {x.Error}");
    }

    private static SegmentedProgress.Mode ModeOf(TorrentInfo t) =>
        t.IsFinished ? SegmentedProgress.Mode.Complete : t.Stalled ? SegmentedProgress.Mode.Idle : t.State switch
        {
            StateCode.DownloadingMetadata => SegmentedProgress.Mode.Searching,
            StateCode.Checking => t.WaitingForCheck ? SegmentedProgress.Mode.Idle : SegmentedProgress.Mode.Active,
            StateCode.Downloading => t.DownloadSpeed > 0 ? SegmentedProgress.Mode.Active : SegmentedProgress.Mode.Waiting,
            _ => SegmentedProgress.Mode.Idle
        };

    protected override void Place(double w, double height)
    {
        if (metrics is not { } m) return;
        double h = height - 1;
        string errorText = texts?.Error ?? "";
        Put(background, 4, 0, w - 8, h);
        Put(line, 16, h, w - 32, 1);
        Put(select, 4, 0, 48, h);
        Put(pause, 52 + m.ButtonStart, Math.Round((h - m.Button) / 2), m.Button, m.Button);
        double x = m.TextStart, tw = m.TextWidth(w), y = Math.Round((h - m.InfoHeight(errorText, w)) / 2);
        Put(name, x, y, tw, m.NameHeight);
        y += m.NameHeight + m.BarGap;
        Put(bar, x, y, tw, m.BarHeight);
        y += m.BarHeight + m.TextGap;
        bool one = m.IsOneLine(w);
        status.Visibility = one ? Visibility.Visible : Visibility.Collapsed;
        state.Visibility = numbers.Visibility = one ? Visibility.Collapsed : Visibility.Visible;
        double speedsWidth = Math.Min(m.SpeedsWidth, tw);
        Put(speeds, x + tw - speedsWidth, y, speedsWidth, m.TextHeight);
        Put(one ? status : state, x, y, tw - speedsWidth - 8, m.TextHeight);
        y += m.TextHeight;
        if (!one)
        {
            Put(numbers, x, y, tw, m.TextHeight);
            y += m.TextHeight;
        }
        Put(error, x, y, tw, m.ErrorHeight(errorText, w));
    }
}
