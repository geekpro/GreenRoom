using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using GreenRoom.Engine;

namespace GreenRoom.UI;

/// Copies of everything the details show. Only this class asks the engine for them, on a thread of its own,
/// so the interface never waits
internal sealed class DetailsData
{
    public sealed record Copy
    {
        public MetaInfo? Meta { get; set; }
        public AdvancedTorrentInfo? Advanced { get; set; }
        public TrackerInfo[]? Trackers { get; set; }
        public PeerInfo[]? Peers { get; set; }
        public FilePriority[] Priorities { get; set; } = Array.Empty<FilePriority>();
        public long? FreeSpace { get; set; }
    }

    [Flags] public enum Part { None = 0, Advanced = 1, Trackers = 2, Peers = 4, Files = 8, All = 15 }

    private readonly TorrentEngine engine;
    private readonly Action<Action> main;
    private readonly SerialQueue queue = new("Details");
    public string? Id { get; private set; }
    public Copy Now { get; private set; } = new();
    private bool isBusy;
    private Part waiting;
    public Action OnChange = () => { };

    public DetailsData(TorrentEngine engine, Action<Action> main) { this.engine = engine; this.main = main; }

    public void Open(string? id)
    {
        Id = id;
        Now = new();
        waiting = Part.None;
        Fetch(Part.All);
    }

    /// Requests that come while an answer is still on its way are put together
    public void Fetch(Part parts)
    {
        if (Id is not { } id) return;
        if (isBusy) { waiting |= parts; return; }
        isBusy = true;
        var copy = Now with { };
        string? folder = engine.Torrent(id)?.DownloadPath;
        queue.Async(() =>
        {
            try
            {
                copy.Meta ??= engine.MetaInfo(id);
                if ((parts & (Part.Advanced | Part.Files)) != 0) copy.Advanced = engine.AdvancedInfo(id) ?? copy.Advanced;
                if (parts.HasFlag(Part.Trackers)) copy.Trackers = engine.Trackers(id)?.OrderBy(t => t.Url, StringComparer.Ordinal).ToArray() ?? copy.Trackers;
                if (parts.HasFlag(Part.Peers)) copy.Peers = engine.Peers(id)?.OrderBy(p => p.Ip, StringComparer.Ordinal).ThenBy(p => p.Port).ToArray() ?? copy.Peers;
                if (parts.HasFlag(Part.Files)) copy.Priorities = engine.FilePriorities(id);
                copy.FreeSpace = folder == null ? null : Files.FreeSpace(folder);
            }
            finally
            {
                main(() =>
                {
                    isBusy = false;
                    if (Id == id)
                    {
                        Now = copy;
                        OnChange();
                    }
                    if (waiting == Part.None && Id == id) return;
                    var next = Id == id ? waiting : Part.All;
                    waiting = Part.None;
                    Fetch(next);
                });
            }
        });
    }
}

/// The names of the tabs. The selected one is bright and has a line under it
internal sealed class TabBar : FreeLayout
{
    private sealed class Tab : BaseButton
    {
        private readonly string text;
        private bool isSelected;
        public bool IsSelected { set { if (isSelected != value) { isSelected = value; AutomationProperties.SetItemStatus(this, value ? "Selected" : ""); InvalidateVisual(); } } }
        public Tab(string text) { this.text = text; AutomationProperties.SetName(this, text); }
        public double TextWidth => Math.Ceiling(Ui.Width(text, 14, true));
        protected override void OnRender(DrawingContext dc)
        {
            Begin(dc);
            double w = RenderSize.Width, h = RenderSize.Height;
            if (IsMouseOver || IsPressed) Fill(dc, new(0, 0, w, h), 0, Theme.Primary, IsPressed ? 0.2 : 0.08);
            var t = Ui.Format(text, 14, isSelected ? Theme.Primary : Theme.TabNotSelected, true, Dpi);
            dc.DrawText(t, new((w - t.Width) / 2, (h - t.Height) / 2));
            if (isSelected) Fill(dc, new((w - t.Width) / 2, h - 3, t.Width, 3), 1.5, Theme.Primary);
            FocusRing(dc, Rect.Inflate(new Rect(RenderSize), -2, -2), 3);
        }
    }

    private readonly Tab[] tabs;
    private readonly Border line = Ui.Line();
    public int Selected { set { for (int i = 0; i < tabs.Length; i++) tabs[i].IsSelected = i == value; } }

    public TabBar(string[] names, Action<int> onSelect)
    {
        Height = 48;
        Add(line);
        tabs = names.Select((name, i) => new Tab(name) { Run = () => onSelect(i) }).ToArray();
        Add(tabs);
    }

    protected override void Place(double w, double h)
    {
        Put(line, 0, h - 1, w, 1);
        /* The rest of the width is shared, as far as the names leave any */
        double extra = Math.Max(0, Math.Min(48, (w - tabs.Sum(t => t.TextWidth)) / tabs.Length)), x = 0;
        foreach (var tab in tabs)
        {
            Put(tab, x, 0, tab.TextWidth + extra, h);
            x += tab.TextWidth + extra;
        }
    }
}

internal sealed class DetailsPane : Border
{
    public enum Tab { State, Info, Files, Trackers, Peers, About }

    private readonly DetailsData data;
    private readonly TabBar tabs;
    private readonly StatePage state = new();
    private readonly InfoPage info;
    private readonly FilesPage files;
    private readonly TrackersPage trackers = new();
    private readonly PeersPage peers = new();
    private readonly AboutPage about;
    private readonly Border page = new();
    private Tab tab;
    private TorrentInfo? torrent;
    private bool isShown;
    public string? Id => data.Id;
    /// While it's hidden nothing is asked or drawn
    public bool IsShown { set { if (value && !isShown) { isShown = true; Refresh(); } isShown = value; } }

    public DetailsPane(TorrentEngine engine, MainView main)
    {
        data = new(engine, a => Dispatcher.BeginInvoke(a));
        info = new(engine, main);
        files = new(engine, main);
        about = new(text => main.ShowMessage(text));
        Background = Theme.Background;
        BorderBrush = Theme.Line;
        BorderThickness = new(1, 0, 0, 0);
        tabs = new(Enum.GetNames(typeof(Tab)), i => Select((Tab)i));
        var column = new DockPanel();
        DockPanel.SetDock(tabs, Dock.Top);
        column.Children.Add(tabs);
        column.Children.Add(page);
        Child = column;
        trackers.OnDelete = url =>
        {
            if (Id is not { } id) return;
            main.Ask("Delete selected tracker?", url, "Delete", () =>
            {
                engine.DeleteTrackers(id, new() { url });
                data.Fetch(DetailsData.Part.Trackers);
            });
        };
        files.OnChange = () => data.Fetch(DetailsData.Part.Files);
        data.OnChange = Show;
        Select(Tab.About);
    }

    /// Null: no torrent. Then only the tab About has something to show
    public void Open(string? id)
    {
        if (id != null && id == Id) return;
        if (id == null) Select(Tab.About); else if (tab == Tab.About || Id == null) Select(Tab.State);
        torrent = null;
        files.Reset();
        info.ScrollToTop();
        data.Open(id);
        Show();
    }

    public void Select(Tab chosen)
    {
        tab = chosen;
        tabs.Selected = (int)chosen;
        Refresh();
    }

    /// With every update of the list
    public void Update(TorrentInfo? t)
    {
        torrent = t;
        if (isShown) Refresh();
    }

    private void Refresh()
    {
        Show();
        if (tab != Tab.About) data.Fetch(tab switch
        {
            Tab.State => DetailsData.Part.Advanced,
            Tab.Files => DetailsData.Part.Files,
            Tab.Trackers => DetailsData.Part.Trackers,
            Tab.Peers => DetailsData.Part.Peers,
            _ => DetailsData.Part.None
        });
    }

    private void Show()
    {
        UIElement? current = tab == Tab.About ? about : Id == null ? null : tab switch
        {
            Tab.State => state, Tab.Info => info, Tab.Files => files, Tab.Trackers => trackers, _ => peers
        };
        if (page.Child != current) page.Child = current;
        if (Id is not { } id) return;
        var copy = data.Now;
        switch (tab)
        {
            case Tab.State: state.Show(torrent, copy); break;
            case Tab.Info: info.Show(id, copy); break;
            case Tab.Files: files.Show(id, torrent, copy); break;
            case Tab.Trackers: trackers.Show(copy.Trackers); break;
            case Tab.Peers: peers.Show(copy.Peers, torrent?.State); break;
        }
    }

    /// The files that the menu of the bar acts on, null if there are none
    public FilesPage? HighlightedFiles => isShown && tab == Tab.Files && Id != null && files.HasHighlight ? files : null;
}

/// Tiles that only show something and never react
internal sealed class StatePage : ScrollingPage
{
    private readonly Dictionary<string, TextBlock> values = new();

    public StatePage()
    {
        Card Make(string title, string? icon)
        {
            var value = values[title] = Ui.Text("", 16, null, 2);
            return new(title, icon, new FrameworkElement[] { value });
        }
        void Row(Card a, Card b)
        {
            var row = new Grid();
            row.ColumnDefinitions.Add(new());
            row.ColumnDefinitions.Add(new() { Width = new(8) });
            row.ColumnDefinitions.Add(new());
            Grid.SetColumn(b, 2);
            row.Children.Add(a);
            row.Children.Add(b);
            Add(row);
        }
        Add(Make("Speed", "speed"));
        Row(Make("Seeds", "hub"), Make("Leechers", "hub"));
        Row(Make("Share ratio", null), Make("Availability", null));
        Row(Make("Downloaded", "download"), Make("ETA", "schedule"));
        Row(Make("Uploaded", "upload"), Make("Pieces", "grid_view"));
        Row(Make("Active time", "schedule"), Make("Seeding time", "schedule"));
    }

    public void Show(TorrentInfo? t, DetailsData.Copy copy)
    {
        var a = copy.Advanced ?? new AdvancedTorrentInfo();
        t ??= new() { Eta = 0 };
        void Set(string title, string text) => values[title].Set(text);
        Set("Speed", $"↓ {Format.Size(t.DownloadSpeed)}/s | ↑ {Format.Size(t.UploadSpeed)}/s");
        Set("Seeds", $"{a.Seeds} ({a.TotalSeeds})");
        Set("Leechers", $"{a.Leechers} ({a.TotalLeechers})");
        Set("Share ratio", Format.Number(a.ShareRatio, 3));
        Set("Availability", Format.Number(a.Availability, 3));
        Set("Downloaded", $"{Format.Size(t.ReceivedBytes)}/{Format.Size(t.TotalBytes)} ({t.Progress}%)");
        Set("ETA", Format.Eta(t.Eta));
        Set("Uploaded", Format.Size(t.UploadedBytes));
        Set("Pieces", $"{a.DownloadedPieces}/{copy.Meta?.Pieces ?? 0} ({Format.Size(copy.Meta?.PieceLength ?? 0)})");
        Set("Active time", Format.Duration(a.ActiveTime));
        Set("Seeding time", Format.Duration(a.SeedingTime));
    }
}

internal sealed class InfoPage : ScrollingPage
{
    private readonly TorrentEngine engine;
    private readonly MainView main;
    private string id = "";
    private readonly TextBlock size = Ui.Text(""), free = Ui.Text("", 14, Theme.SecondaryText), added = Ui.Text(""), created = Ui.Text("");
    private readonly TextBox name = Selectable(), folder = Selectable(), checksum = Selectable(), comment = Selectable(), program = Selectable();
    private readonly Switch sequential = new("Sequential download"), edges = new("Download first and last pieces first");
    private readonly TextBlock[] session = Enumerable.Range(0, 4).Select(_ => Ui.Text("")).ToArray();
    private readonly Card createdCard, commentCard, programCard;

    /// A text that can be marked and copied
    private static TextBox Selectable() => new()
    {
        IsReadOnly = true, TextWrapping = TextWrapping.Wrap, Background = Brushes.Transparent, BorderThickness = new(0), Padding = new(-2, 0, -2, 0),
        Foreground = Theme.Text, SelectionBrush = Theme.Outline, FontSize = 16, FontFamily = Theme.Font, IsTabStop = false, FocusVisualStyle = null
    };

    public InfoPage(TorrentEngine engine, MainView main)
    {
        this.engine = engine;
        this.main = main;
        FrameworkElement Option(string text, Switch control, Action<bool> change)
        {
            control.OnChange = change;
            return Ui.Between(Ui.Text(text, 16, null, 3), control, 8);
        }
        IconButton Button(string icon, string text, Action run) => new(icon, text, 40, run) { IsTonal = true, Color = Theme.OnSecondaryContainer };
        Add(new Card("Size and files", "storage", new FrameworkElement[] { size, free }));
        Add(new Card("Name", null, new FrameworkElement[] { name }, Button("edit", "Edit torrent name", ChangeName)));
        Add(new Card("Download folder", "folder", new FrameworkElement[] { folder }, Button("folder", "Choose folder", ChangeFolder)));
        Add(new Card("Options", "tune", new[]
        {
            Option("Sequential download", sequential, v => engine.SetSequentialDownload(id, v)),
            Option("Download first and last pieces first", edges, v => engine.SetFirstLastPiecePriority(id, v))
        }));
        Add(new Card("Since the app was started", "speed", session));
        Add(new Card("Checksum", "lock", new FrameworkElement[] { checksum }));
        Add(new Card("Added", "calendar_month", new FrameworkElement[] { added }));
        Add(createdCard = new("Created", "calendar_month", new FrameworkElement[] { created }));
        Add(commentCard = new("Comment", "comment", new FrameworkElement[] { comment }));
        Add(programCard = new("Created in program", "edit", new FrameworkElement[] { program }));
    }

    public void Show(string shown, DetailsData.Copy copy)
    {
        id = shown;
        if (engine.Torrent(id) is not { } torrent) return;
        var meta = copy.Meta ?? new MetaInfo();
        static void Set(TextBox box, string text) { if (box.Text != text) box.Text = text; }
        static void When(Card card, bool visible) => card.Visibility = visible ? Visibility.Visible : Visibility.Collapsed;
        size.Set($"{Format.Size(meta.Size)} • {Format.Count(meta.FileCount, "file", "files")}");
        free.Set(copy.FreeSpace is { } f ? $"{Format.Size(f)} free" : "");
        Set(name, torrent.Name);
        Set(folder, torrent.DownloadPath);
        sequential.IsOn = torrent.SequentialDownload;
        edges.IsOn = torrent.FirstLastPiecePriority;
        var stats = engine.SessionStats;
        session[0].Set($"Downloaded: {Format.Size(stats.Downloaded)}");
        session[1].Set($"Uploaded: {Format.Size(stats.Uploaded)}");
        session[2].Set($"Computers in the DHT network: {stats.DhtNodes}");
        session[3].Set($"Listening port: {(stats.Port <= 0 ? "N/A" : stats.Port.ToString())}");
        Set(checksum, id);
        added.Set(Format.Date(torrent.DateAdded));
        created.Set(Format.Date(meta.CreationDate * 1000));
        When(createdCard, meta.CreationDate != 0);
        Set(comment, meta.Comment);
        When(commentCard, meta.Comment != "");
        Set(program, meta.CreatedBy);
        When(programCard, meta.CreatedBy != "");
    }

    private void ChangeName()
    {
        if (engine.Torrent(id)?.Name is not { } old) return;
        string which = id;
        var field = new Field(null) { Text = old };
        main.Show(new Dialog("Edit torrent name", new UIElement[] { field }, "OK", () =>
        {
            string text = field.Text.Trim();
            if (text == "") { field.SetError("Enter a name"); return false; }
            engine.SetName(which, text);
            return true;
        }, first: field.Input));
    }

    private void ChangeFolder()
    {
        if (engine.Torrent(id)?.DownloadPath is not { } old) return;
        string which = id;
        main.ChooseFolder("Select a folder to save", old, path => engine.SetDownloadFolder(which, path));
    }
}

/// Null: the way up
internal sealed record FileRow(FileTree.Item? Item, bool IsHighlighted = false);

internal sealed class FileCell : FreeLayout
{
    public new const double Height = 90;
    private readonly Border background = new() { CornerRadius = new(12) }, bar = new() { Background = Theme.SegmentOff, CornerRadius = new(2) },
        filled = new() { Background = Theme.Primary, CornerRadius = new(2) };
    private readonly Box check = new() { Color = Theme.SecondaryText };
    private readonly MiddleText name = new(16);
    private readonly TextBlock details = Ui.Text("", 14, Theme.SecondaryText);
    private readonly Picture icon = new("", 24);
    private FileRow row = new(null);
    public Action<string, bool> OnCheck = (_, _) => { };

    public FileCell()
    {
        Add(background, icon, check, name, details, bar, filled);
        check.OnChange = v => { if (row.Item is { } item) OnCheck(item.Name, v); };
    }

    private static string PriorityName(FilePriority? p) => p?.ToString() ?? "Mixed";

    public void Show(FileRow shown)
    {
        row = shown;
        background.Background = row.IsHighlighted ? Theme.Highlight : null;
        icon.Shape = row.Item == null ? "arrow_upward_alt" : row.Item.IsFile ? "file" : "folder";
        foreach (var view in new UIElement[] { check, details, bar, filled }) view.Visibility = row.Item == null ? Visibility.Hidden : Visibility.Visible;
        name.Text = row.Item?.Name ?? "..";
        AutomationProperties.SetName(this, row.Item?.Name ?? "Up");
        if (row.Item is { } item)
        {
            int percent = item.Size == 0 ? 100 : (int)(item.ReceivedBytes * 100 / item.Size);
            check.State = item.Priority != FilePriority.Ignore;
            check.Describe($"Download {item.Name}");
            details.Set($"{PriorityName(item.Priority)} • {Format.Size(item.ReceivedBytes)}/{Format.Size(item.Size)} • {percent}%\nAvailability: "
                + (item.Availability < 0 ? "N/A" : $"{Format.Number(Math.Min(1, item.Availability) * 100, 1)}%"));
            if (percent == 100) bar.Visibility = filled.Visibility = Visibility.Hidden;
        }
        InvalidateMeasure();
    }

    protected override void Place(double w, double h)
    {
        Put(icon, 16, (h - 24) / 2, 24, 24);
        Put(background, 4, 1, w - 8, h - 2);
        Put(check, w - 56, 0, 48, h);
        if (row.Item is not { } item) { Put(name, 52, (h - 24) / 2, w - 68, 24); return; }
        Put(name, 52, 9, w - 52 - 58, 24);
        double width = Math.Max(0, w - 52 - 60);
        Put(bar, 52, 36, width, 4);
        Put(filled, 52, 36, item.Size == 0 ? width : width * item.ReceivedBytes / item.Size, 4);
        Put(details, 52, 43, width, 40);
    }
}

internal sealed class FilesPage : DockPanel
{
    private readonly TorrentEngine engine;
    private readonly MainView main;
    private readonly TextBlock sizes = Ui.Text("", 14, bold: true), free = Ui.Text("", 14, Theme.SecondaryText), empty = Ui.Text("", 16, Theme.SecondaryText);
    private readonly DockPanel top = new() { Height = 56 };
    private readonly Rows<FileRow, FileCell> list;
    private FileTree? tree;
    private string id = "";
    private readonly HashSet<string> highlighted = new();
    private long? freeSpace;
    public Action OnChange = () => { };

    public FilesPage(TorrentEngine engine, MainView main)
    {
        this.engine = engine;
        this.main = main;
        list = new(r => r.Item?.Name ?? "..", (r, _) => r.Item == null ? 48 : FileCell.Height,
            () => new FileCell { OnCheck = (name, on) => SetPriority(new[] { name }, on ? FilePriority.Normal : FilePriority.Ignore) }, (cell, r) => cell.Show(r))
        {
            OnClick = Clicked, OnDoubleClick = DoubleClicked
        };
        var texts = Ui.Column(0, sizes, free);
        var row = Ui.Row(8, new Picture("checklist", 24), texts);
        row.Margin = new(16, 0, 16, 0);
        var line = Ui.Line();
        SetDock(line, Dock.Bottom);
        top.Children.Add(line);
        top.Children.Add(row);
        SetDock(top, Dock.Top);
        empty.TextAlignment = TextAlignment.Center;
        empty.VerticalAlignment = VerticalAlignment.Center;
        SetDock(empty, Dock.Top);
        Children.Add(top);
        var both = new Grid();
        both.Children.Add(list);
        both.Children.Add(empty);
        Children.Add(both);
    }

    public void Reset()
    {
        tree = null;
        highlighted.Clear();
        list.Update(Array.Empty<FileRow>());
        list.ScrollToTop();
    }

    public void Show(string shown, TorrentInfo? t, DetailsData.Copy copy)
    {
        id = shown;
        freeSpace = copy.FreeSpace;
        if (tree == null && copy.Meta is { Files.Length: > 0 } meta) tree = new(meta.Files);
        top.Visibility = list.Visibility = tree == null ? Visibility.Collapsed : Visibility.Visible;
        empty.Visibility = tree != null ? Visibility.Collapsed : Visibility.Visible;
        empty.Set(t != null && (t.State == StateCode.DownloadingMetadata || t.TotalBytes == 0) ? "Waiting for metadata" : "Loading");
        if (tree == null) return;
        tree.Update(copy.Priorities);
        tree.Update(copy.Advanced?.FilesReceivedBytes ?? Array.Empty<long>(), copy.Advanced?.FilesAvailability ?? Array.Empty<double>());
        free.Set(copy.FreeSpace is { } f ? $"{Format.Size(f)} free" : "");
        ShowRows();
    }

    private void ShowRows()
    {
        if (tree == null) return;
        sizes.Set($"{Format.Size(tree.SelectedSize)} of {Format.Size(tree.TotalSize)} selected");
        var rows = tree.Items.Select(i => new FileRow(i, highlighted.Contains(i.Name)));
        list.Update(tree.HasParent ? rows.Prepend(new(null)) : rows);
    }

    public bool HasHighlight => highlighted.Count > 0;

    /// Null if they have different ones
    public FilePriority? HighlightedPriority
    {
        get
        {
            var all = tree?.Items.Where(i => highlighted.Contains(i.Name)).Select(i => i.Priority).Distinct().ToArray();
            return all?.Length == 1 ? all[0] : null;
        }
    }

    public void SetHighlightedPriority(FilePriority priority)
    {
        var names = highlighted.ToArray();
        highlighted.Clear();
        SetPriority(names, priority);
    }

    private void SetPriority(string[] names, FilePriority priority)
    {
        if (tree == null) return;
        var indexes = tree.Indexes(names);
        engine.SetFilePriorities(id, indexes.ToDictionary(i => i, _ => priority));
        tree.Set(indexes, priority);
        ShowRows();
        if (freeSpace < tree.SelectedSize) main.ShowMessage("Not enough free space there to download the selected files.");
        OnChange();
    }

    private void Toggle(string name) { if (!highlighted.Remove(name)) highlighted.Add(name); }

    private void Clicked(FileRow row)
    {
        if (row.Item == null) return;
        Toggle(row.Item.Name);
        ShowRows();
    }

    private void DoubleClicked(FileRow row)
    {
        if (tree == null) return;
        if (row.Item is not { } item)
        {
            /* What can't be seen can't be changed */
            highlighted.Clear();
            tree.Up();
        }
        else if (item.IsFile)
        {
            /* The first of the two clicks has changed the highlight */
            Toggle(item.Name);
            Open(item);
        }
        else
        {
            highlighted.Clear();
            tree.Enter(item.Name);
        }
        ShowRows();
    }

    private void Open(FileTree.Item item)
    {
        if (item.Index is not { } index || tree?.Path(index) is not { } path || engine.Torrent(id) is not { } torrent) return;
        const string notDownloaded = "Can't open file. Insufficient data downloaded.";
        bool isUnfinished = item.ReceivedBytes < item.Size && FileKind.IsMedia(item.Name);
        if (isUnfinished && item.ReceivedBytes == 0) { main.ShowMessage(notDownloaded); return; }
        if (isUnfinished && !(torrent.SequentialDownload && torrent.FirstLastPiecePriority))
        {
            /* A player needs the start of the file, often its end too, and then one piece after the other */
            main.ShowMessage("To play while downloading, enable both switches under Options in the Info tab.", MessageBar.Time + 2);
            return;
        }
        string file = Path.Combine(torrent.DownloadPath, path.Replace('/', '\\'));
        Task.Run(() =>
        {
            bool canOpen = File.Exists(file) && (!isUnfinished || FileKind.HasStart(file));
            Dispatcher.BeginInvoke(new Action(() =>
            {
                if (!canOpen) main.ShowMessage(item.ReceivedBytes < item.Size ? notDownloaded : "Can't open file. It may have been moved or deleted.");
                else if (!Shell.Open(file)) main.ShowMessage("Can't open file. No app on this PC can open it.");
            }));
        });
    }
}

internal sealed class TrackerCell : FreeLayout
{
    private readonly MiddleText url = new(16);
    private readonly TextBlock status = Ui.Text("", 14, Theme.SecondaryText), message = Ui.Text("", 14, Theme.SecondaryText, 3);
    private readonly Border line = Ui.Line();
    public TrackerCell() => Add(url, status, message, line);

    public static double HeightOf(TrackerInfo t, double width) => t.Message == "" ? 60
        : 62 + Math.Min(Math.Ceiling(Ui.Format(t.Message, 14, Brushes.Black, false, 1, Math.Max(50, width - 29)).Height), Math.Ceiling(Ui.LineHeight(14)) * 3);

    public void Show(TrackerInfo t)
    {
        url.Text = t.Url;
        status.Set(t.Status switch
        {
            TrackerInfo.Condition.Working => "Working", TrackerInfo.Condition.Updating => "Updating…",
            TrackerInfo.Condition.NotContacted => "Not contacted yet", TrackerInfo.Condition.NotWorking => "Not working", _ => ""
        });
        status.Foreground = t.Status == TrackerInfo.Condition.NotWorking ? Theme.Error : t.Status == TrackerInfo.Condition.Working ? Theme.Primary : Theme.SecondaryText;
        message.Set(t.Message);
        AutomationProperties.SetName(this, $"{t.Url}, {status.Text} {t.Message}");
    }

    protected override void Place(double w, double h)
    {
        Put(url, 14, 8, w - 28, 24);
        Put(status, 14, 31, w - 28, 20);
        Put(message, 14, 51, w - 28, h - 58);
        Put(line, 16, h - 1, w - 32, 1);
    }
}

internal sealed class TrackersPage : Grid
{
    private readonly Rows<TrackerInfo, TrackerCell> list = new(t => t.Url, TrackerCell.HeightOf, () => new TrackerCell(), (cell, t) => cell.Show(t));
    private readonly Placeholder empty = new();
    public Action<string> OnDelete = _ => { };

    public TrackersPage()
    {
        list.MenuFor = t => Menu.Make(Menu.Item("Copy address", () => Shell.Copy(t.Url)), Menu.Item("Delete tracker", () => OnDelete(t.Url)));
        Children.Add(list);
        Children.Add(empty);
    }

    public void Show(TrackerInfo[]? trackers)
    {
        empty.Set(trackers == null ? "Loading" : "No trackers");
        empty.Visibility = trackers?.Length > 0 ? Visibility.Collapsed : Visibility.Visible;
        list.Update(trackers ?? Array.Empty<TrackerInfo>());
    }
}

internal sealed class PeerCell : FreeLayout
{
    public new const double Height = 55;
    private readonly TextBlock address = Ui.Text("", 14), security = Ui.Text("", 14), speeds = Ui.Text("", 14, Theme.Primary), details = Ui.Text("", 12, Theme.SecondaryText);
    private readonly Border line = Ui.Line();

    public PeerCell()
    {
        speeds.TextAlignment = TextAlignment.Right;
        Add(address, security, speeds, details, line);
    }

    public void Show(PeerInfo p)
    {
        address.Set(p.Ip);
        address.Tip(p.Ip);
        security.Set(p.Security == PeerInfo.Safety.Encrypted ? "Encrypted" : p.Security == PeerInfo.Safety.NotEncrypted ? "Not encrypted" : "Connecting");
        security.Foreground = p.Security == PeerInfo.Safety.NotEncrypted ? Theme.NotEncrypted : Theme.SecondaryText;
        speeds.Set(Format.TileSpeeds(p.DownSpeed, p.UpSpeed));
        string kind = p.Connection == PeerInfo.Kind.Web ? "Web" : p.Connection == PeerInfo.Kind.Utp ? "µTP" : "BitTorrent";
        details.Set($"Has {p.Progress}%, {kind}{(p.Client == "" ? "" : $", {p.Client}")}, ↓ {Format.Size(p.TotalDownload)} ↑ {Format.Size(p.TotalUpload)} in total");
        details.Tip(details.Text);
        AutomationProperties.SetName(this, $"{p.Ip}, {security.Text}, {speeds.Text}, {details.Text}");
    }

    protected override void Place(double w, double h)
    {
        double speedsWidth = Math.Min(170, w * 0.45), rest = Math.Max(0, w - 28 - speedsWidth), addressWidth = w < 400 ? rest * 0.55 : Math.Min(rest * 0.6, 260);
        Put(address, 14, 8, addressWidth, 20);
        Put(security, 14 + addressWidth + 4, 8, rest - addressWidth - 8, 20);
        Put(speeds, w - 14 - speedsWidth, 8, speedsWidth, 20);
        Put(details, 14, 29, w - 28, 18);
        Put(line, 16, h - 1, w - 32, 1);
    }
}

internal sealed class PeersPage : Grid
{
    private readonly TextBlock summary = Ui.Text("", 14, bold: true);
    private readonly Rows<PeerInfo, PeerCell> list = new(p => $"{p.Ip} {p.Port}", (_, _) => PeerCell.Height, () => new PeerCell(), (cell, p) => cell.Show(p));
    private readonly Placeholder empty = new();

    public PeersPage()
    {
        list.MenuFor = p => Menu.Make(Menu.Item("Copy address", () => Shell.Copy(p.Ip)));
        summary.Margin = new(14, 10, 14, 0);
        summary.VerticalAlignment = VerticalAlignment.Top;
        list.Margin = new(0, 40, 0, 0);
        Children.Add(summary);
        Children.Add(list);
        Children.Add(empty);
    }

    public void Show(PeerInfo[]? peers, StateCode? state)
    {
        empty.Set(peers == null ? "Loading" : state switch
        {
            StateCode.Paused => "Paused. No peers connected",
            StateCode.Downloading or StateCode.DownloadingMetadata or StateCode.Seeding => "No peers connected. Attempting to reconnect…",
            _ => "No peers connected"
        });
        var all = peers ?? Array.Empty<PeerInfo>();
        empty.Visibility = all.Length > 0 ? Visibility.Collapsed : Visibility.Visible;
        summary.Visibility = all.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        /* Peers that are still being called aren't counted */
        summary.Set($"{Format.Count(all.Count(p => p.Security != PeerInfo.Safety.Unknown), "peer", "peers")}, {all.Count(p => p.Security == PeerInfo.Safety.Encrypted)} encrypted");
        list.Update(all);
    }
}
