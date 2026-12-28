using System;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;

namespace GreenRoom.UI;

/// The bar at the top. It never moves, and everything else opens underneath it
internal sealed class TopBar : FreeLayout
{
    public new const double Height = 56;
    private const string SampleSpeeds = "↓ 88.8 MB/s | ↑ 888 kB/s", SampleSpeed = "↓ 88.8 MB/s";
    private const double SpeedSize = 16, MinScale = 0.8;

    /// IsListShown: the list and not e.g. the settings
    public readonly record struct Status(int Total, int Checked, bool IsPaneShown, bool IsListShown, bool IsNarrow)
    {
        /// What can't be seen can't be changed by accident either
        public bool IsListVisible => IsListShown && !(IsNarrow && IsPaneShown);
    }

    private Status state = new(0, 0, false, true, false);
    public Status State { get => state; set { if (state != value) { state = value; Update(); } } }
    public bool ShowSpeeds { set => speeds.Visibility = value ? Visibility.Visible : Visibility.Hidden; }
    private bool isStacked;
    private long down, up;

    public readonly Box SelectAll = new("Select all");
    private readonly TextBlock speeds = new() { Foreground = Theme.Primary, FontWeight = FontWeights.SemiBold, FontSize = SpeedSize, TextAlignment = TextAlignment.Right };
    public readonly IconButton Delete = new("delete", "Remove"), Pane = new("info_pane", "Show details"), Settings = new("settings", "Settings"),
        MenuButton = new("more_vert", "Menu");
    private readonly Border line = Ui.Line();

    public TopBar()
    {
        Background = Theme.Bar;
        Add(SelectAll, speeds, Delete, Pane, Settings, MenuButton, line);
        SetTotals(0, 0);
        Update();
    }

    /// The sum of what the tiles show
    public void SetTotals(long download, long upload)
    {
        down = download;
        up = upload;
        speeds.Set(Format.TotalSpeeds(download, upload, isStacked));
    }

    private void Update()
    {
        SelectAll.State = state.Checked == 0 ? false : state.Checked >= state.Total ? true : null;
        SelectAll.IsEnabled = state.IsListVisible && state.Total > 0;
        SelectAll.Visibility = state.IsNarrow && !state.IsListVisible ? Visibility.Hidden : Visibility.Visible;
        SelectAll.Text = state.IsNarrow ? "" : "Select all";
        AutomationProperties.SetName(SelectAll, "Select all");
        /* Only there when it can do something. It keeps its place, so that no other button moves */
        Delete.Visibility = state.IsListVisible && state.Checked > 0 ? Visibility.Visible : Visibility.Hidden;
        Pane.IsEnabled = state.IsListShown;
        Pane.Icon = state.IsPaneShown ? "info_pane_on" : "info_pane";
        Pane.Describe(state.IsPaneShown ? "Hide details" : "Show details");
        InvalidateMeasure();
    }

    protected override void Place(double w, double h)
    {
        Put(line, 0, h - 1, w, 1);
        double x = w - 4;
        foreach (var button in new[] { MenuButton, Settings, Pane, Delete })
        {
            x -= 48;
            Put(button, x, (h - 48) / 2, 48, 48);
        }
        /* Right above the boxes of the tiles */
        double box = state.IsNarrow ? 48 : 24 + 18 + Math.Ceiling(Ui.Width("Select all", 16, true)) + 6;
        Put(SelectAll, 4, 0, box, h);
        double left = SelectAll.Visibility != Visibility.Visible ? 12 : 4 + box + 8, room = Math.Max(0, x - 2 - left);
        FitSpeeds(room);
        double height = Math.Ceiling(Ui.LineHeight(speeds.FontSize)) * (isStacked ? 2 : 1);
        Put(speeds, left, Math.Round((h - height) / 2) - 1, room, height + 2);
    }

    /// Smaller text if necessary, and two lines if that isn't enough. It depends only on the space and not on the
    /// current numbers, so nothing changes its size while they count
    private void FitSpeeds(double width)
    {
        double Measure(string text) => Ui.Width(text, SpeedSize, true) + 6;
        double scale = Math.Min(1, width / Measure(SampleSpeeds));
        bool stacked = scale < MinScale;
        if (stacked) scale = Math.Min(MinScale, width / Measure(SampleSpeed));
        double size = Math.Max(8, SpeedSize * scale);
        if (speeds.FontSize != size) speeds.FontSize = size;
        if (stacked == isStacked) return;
        isStacked = stacked;
        SetTotals(down, up);
    }
}
