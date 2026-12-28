using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Animation;
using GreenRoom.Engine;
using Microsoft.Win32;

namespace GreenRoom.UI;

/// Everything in the window: the bar, the list, the details beside or above it, and pages and questions in front of them
internal sealed class MainView : Grid
{
    private const double Narrow = 680, MinListWidth = 380, SlideTime = 0.2;

    private readonly TorrentEngine engine;
    public readonly Window Window;
    private Settings Settings => engine.Settings;
    private readonly TopBar bar = new();
    private readonly Grid body = new() { ClipToBounds = true }, listArea = new() { HorizontalAlignment = HorizontalAlignment.Left };
    private readonly Rows<TileItem, TorrentTile> list;
    private readonly Placeholder empty = new();
    private readonly DaisyWheel wheel = new();
    private readonly IconButton addButton = new("add", "Add a torrent", 56);
    private readonly DetailsPane details;
    private readonly TranslateTransform shift = new();
    private readonly MessageBar messages = new();
    private UIElement? overlay;
    private SettingsPage? settingsPage;

    private TorrentInfo[] torrents = Array.Empty<TorrentInfo>();
    private bool isLoaded, isPaneShown, isSliding;
    private readonly HashSet<string> selected = new();
    private TileMetrics metrics;
    /// A click on a notification that came before the list
    private string? openLater;
    public Action OnQuit = () => { };

    public MainView(TorrentEngine engine, Window window)
    {
        this.engine = engine;
        Window = window;
        Background = Theme.Background;
        metrics = TileMetrics.Of(Settings.TileSize);
        RowDefinitions.Add(new() { Height = new(TopBar.Height) });
        RowDefinitions.Add(new());
        list = new(i => i.Torrent.Id, (i, w) => metrics.Height(TileTexts.ErrorOf(i.Torrent), w), MakeTile,
            (tile, i) => tile.Show(i, metrics, i.Torrent.Id == HighlightedId, selected.Contains(i.Torrent.Id)))
        {
            OnClick = i => Clicked(i.Torrent.Id),
            /* So that the button never covers the last tile */
            BottomSpace = 88
        };
        details = new(engine, this) { HorizontalAlignment = HorizontalAlignment.Left, RenderTransform = shift, Visibility = Visibility.Collapsed };
        empty.Set("No torrents");
        empty.Visibility = Visibility.Collapsed;
        addButton.IsTonal = true;
        addButton.Corner = 16;
        addButton.Tone = Theme.PrimaryContainer;
        addButton.Color = Theme.OnPrimaryContainer;
        addButton.HorizontalAlignment = HorizontalAlignment.Right;
        addButton.VerticalAlignment = VerticalAlignment.Bottom;
        addButton.Margin = new(0, 0, 20, 16);
        addButton.Run = ShowAddMenu;
        foreach (var view in new UIElement[] { list, empty, wheel, addButton }) listArea.Children.Add(view);
        body.Children.Add(listArea);
        body.Children.Add(details);
        SetRow(body, 1);
        SetRow(messages, 1);
        SetZIndex(messages, 1);
        Children.Add(bar);
        Children.Add(body);
        Children.Add(messages);
        bar.SelectAll.OnChange = _ => SelectAll();
        bar.Delete.Run = RemoveSelected;
        bar.Pane.Run = () => SetPane(!isPaneShown, true);
        bar.Settings.Run = ToggleSettings;
        bar.MenuButton.Run = ShowMenu;
        bar.ShowSpeeds = Settings.ShowTotalSpeeds;
        body.SizeChanged += (_, _) => Arrange();
        Settings.Changed += key => Dispatcher.BeginInvoke(new Action(() => SettingChanged(key)));
    }

    /// When the window appears for the first time
    public void RestorePane() { if (Settings.DetailsShown && !IsNarrow) SetPane(true, false, false); }

    private void SettingChanged(Settings.Key key)
    {
        if (key == Settings.Key.TileSize)
        {
            metrics = TileMetrics.Of(Settings.TileSize);
            list.Rebuild();
        }
        else if (key == Settings.Key.ShowTotalSpeeds) bar.ShowSpeeds = Settings.ShowTotalSpeeds;
    }

    /* Layout */

    private double FullWidth => body.ActualWidth;
    private bool IsNarrow => FullWidth < Narrow;
    private double ListWidth => IsNarrow ? 0 : Math.Max(MinListWidth, Math.Round(FullWidth / 2));

    private void Arrange()
    {
        listArea.Width = isPaneShown && !IsNarrow ? ListWidth : FullWidth;
        details.Width = Math.Max(0, FullWidth - ListWidth);
        if (!isSliding)
        {
            shift.BeginAnimation(TranslateTransform.XProperty, null);
            shift.X = ListWidth;
            details.Visibility = isPaneShown ? Visibility.Visible : Visibility.Collapsed;
        }
        UpdateBar();
    }

    /// By hand: remembered for the next start
    private void SetPane(bool shown, bool byHand, bool animate = true)
    {
        if (byHand && !IsNarrow) Settings.DetailsShown = shown;
        if (shown && details.Id == null && torrents.Length > 0) details.Open(torrents[0].Id);
        if (shown != isPaneShown)
        {
            isPaneShown = shown;
            details.IsShown = shown;
            if (shown) ShowDetails();
            isSliding = animate && Ticker.IsAnimationAllowed && Window.IsVisible;
            if (isSliding) Slide(shown);
            Arrange();
        }
        list.Refresh();
        UpdateBar();
    }

    private void Slide(bool shown)
    {
        double from = details.Visibility == Visibility.Visible ? shift.X : FullWidth;
        details.Visibility = Visibility.Visible;
        var move = new DoubleAnimation(from, shown ? ListWidth : FullWidth, TimeSpan.FromSeconds(SlideTime)) { EasingFunction = new CubicEase { EasingMode = EasingMode.EaseInOut } };
        move.Completed += (_, _) =>
        {
            if (isPaneShown != shown) return;
            isSliding = false;
            Arrange();
        };
        shift.BeginAnimation(TranslateTransform.XProperty, move);
    }

    private void UpdateBar() => bar.State = new(torrents.Length, selected.Count, isPaneShown, overlay == null, IsNarrow);

    /* The list */

    private TorrentTile MakeTile() => new()
    {
        OnPause = t => engine.SetPaused(new[] { t.Id }, !TileTexts.IsPaused(t)),
        OnSelect = (t, on) => { if (on) selected.Add(t.Id); else selected.Remove(t.Id); UpdateBar(); }
    };

    /// Only beside the list. In a narrow window the details slide over the highlighted tile
    private string? HighlightedId => isPaneShown && !IsNarrow ? details.Id : null;

    public void Update(TorrentInfo[] now)
    {
        torrents = now;
        isLoaded = true;
        wheel.Visibility = Visibility.Collapsed;
        empty.Visibility = now.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        selected.IntersectWith(now.Select(t => t.Id));
        if (details.Id is { } open && now.All(t => t.Id != open))
        {
            /* It was removed */
            details.Open(null);
            if (IsNarrow && isPaneShown) SetPane(false, false);
        }
        list.Update(now.Select((t, i) => new TileItem(t, i == now.Length - 1)));
        bar.SetTotals(now.Sum(t => t.DownloadSpeed), now.Sum(t => t.UploadSpeed));
        if (openLater is { } later)
        {
            openLater = null;
            OpenTorrent(later);
        }
        ShowDetails();
        settingsPage?.Refresh();
        UpdateBar();
    }

    private void ShowDetails() => details.Update(torrents.FirstOrDefault(t => t.Id == details.Id));

    private void Clicked(string id)
    {
        /* The second click closes it, like the button in the bar */
        if (isPaneShown && details.Id == id) SetPane(false, true); else Show(id);
    }

    private void Show(string id)
    {
        details.Open(id);
        ShowDetails();
        if (!isPaneShown) SetPane(true, false);
        list.Refresh();
    }

    /// From a notification
    public void OpenTorrent(string id)
    {
        if (!isLoaded) { openLater = id; return; }
        if (torrents.All(t => t.Id != id)) return;
        CloseOverlay();
        Show(id);
    }

    /* Actions for the checked torrents */

    private void SelectAll()
    {
        bool all = torrents.All(t => selected.Contains(t.Id));
        selected.Clear();
        if (!all) selected.UnionWith(torrents.Select(t => t.Id));
        list.Refresh();
        UpdateBar();
    }

    private void ShowMenu()
    {
        var ids = selected.ToArray();
        bool canAct = bar.State.IsListVisible && ids.Length > 0;
        MenuItem priorities;
        if (overlay == null && details.HighlightedFiles is { } files)
        {
            var now = files.HighlightedPriority;
            priorities = Menu.Sub("Set file priority", true, new[] { FilePriority.High, FilePriority.Normal, FilePriority.Low, FilePriority.Ignore }
                .Select(p => Menu.Item($"{p}", () => files.SetHighlightedPriority(p), true, now == p)));
        }
        else
        {
            var common = torrents.Where(t => selected.Contains(t.Id)).Select(t => t.Priority).Distinct().ToArray();
            priorities = Menu.Sub("Set priority", canAct, new[] { ("High", 1), ("Normal", 0), ("Low", -1) }
                .Select(p => Menu.Item(p.Item1, () => engine.SetPriority(ids, p.Item2), true, common.Length == 1 && common[0] == p.Item2)));
        }
        Menu.Open(bar.MenuButton, true, false,
            Menu.Item("Pause", () => engine.SetPaused(ids, true), canAct), Menu.Item("Resume", () => engine.SetPaused(ids, false), canAct), priorities,
            Menu.Item("Force recheck", () => engine.ForceRecheck(ids), canAct), Menu.Item("Force announce", () => engine.ForceAnnounce(ids), canAct),
            Menu.Item("Remove torrent", RemoveSelected, canAct), new Separator(), Menu.Item("Exit GreenRoom", () => OnQuit()));
    }

    /// Completed torrents leave the list at once and keep their files. Unfinished ones are removed only after a question
    private void RemoveSelected()
    {
        var chosen = torrents.Where(t => selected.Contains(t.Id)).ToArray();
        var done = chosen.Where(t => t.IsFinished).Select(t => t.Id).ToArray();
        var unfinished = chosen.Where(t => !t.IsFinished).ToArray();
        if (done.Length > 0)
        {
            engine.Delete(done, false);
            selected.ExceptWith(done);
            list.Refresh();
            UpdateBar();
        }
        if (unfinished.Length == 0) return;
        var ids = unfinished.Select(t => t.Id).ToArray();
        var content = new List<UIElement> { Ui.Text(ids.Length == 1 ? $"“{unfinished[0].Name}” has not finished downloading." : $"{ids.Length} torrents have not finished downloading.", 16, null, 6) };
        if (done.Length > 0)
            content.Add(Ui.Text((done.Length == 1 ? "The 1 finished torrent you checked was taken off the list and its files were kept."
                : $"The {done.Length} finished torrents you checked were taken off the list and their files were kept.")
                + " This question and the option below are only about the unfinished ones.", 14, Theme.SecondaryText, 6));
        var data = new Box("Also delete downloaded data") { BoxCenter = 12, Bold = false, TextColor = Theme.Text, HorizontalAlignment = HorizontalAlignment.Left };
        content.Add(data);
        Show(new Dialog("Remove unfinished?", content.ToArray(), "Remove", () =>
        {
            engine.Delete(ids, data.State == true);
            selected.ExceptWith(ids);
            UpdateBar();
            return true;
        }));
    }

    /* Adding */

    private void ShowAddMenu() => Menu.Open(addButton, true, true, Menu.Item("Create torrent", ShowCreatePage, icon: "edit"),
        Menu.Item("Add link", ShowLinkDialog, icon: "link"), Menu.Item("Open file", ChooseTorrentFile, icon: "file"));

    private void ShowLinkDialog()
    {
        var field = new Field(null);
        string text = Shell.Clipboard();
        if (Link.IsLikely(text)) field.Text = text.Trim();
        Show(new Dialog("Enter the infohash value, magnet link, or HTTP/S link", new UIElement[] { field }, "Add", () =>
        {
            if (field.Text.Trim() == "") { field.SetError("Enter the link"); return false; }
            if (Link.Parse(field.Text) is not { } link) { field.SetError("Invalid link"); return false; }
            Add(link);
            return true;
        }, first: field.Input));
    }

    private void ChooseTorrentFile()
    {
        var dialog = new OpenFileDialog { Title = "Open torrent files", Filter = "Torrent files|*.torrent|All files|*.*", Multiselect = true };
        if (dialog.ShowDialog(Window) == true) foreach (string file in dialog.FileNames) AddFile(file);
    }

    public void Add(Link link)
    {
        if (link.IsMagnet) engine.AddMagnet(link.Address, r => Answer(r)); else engine.AddWebLink(link.Address, r => Answer(r));
    }

    public void AddFile(string file) => engine.AddTorrentFile(file, null, r => Answer(r));

    /// What was clicked or dropped somewhere: a link or a file. Used once, now. Nothing is kept for later
    public void Open(string item)
    {
        if (item.StartsWith("file:", StringComparison.OrdinalIgnoreCase) && Uri.TryCreate(item, UriKind.Absolute, out var uri)) item = uri.LocalPath;
        if (item.Length > 2 && (item[1] == ':' || item.StartsWith(@"\\")) || File.Exists(item)) AddFile(item);
        else if (Link.Parse(item) is { } link) Add(link);
        else ShowMessage("This link could not be added. It is neither a magnet link nor a torrent file.");
    }

    public void Answer(AddResult r, bool silent = false)
    {
        string? text = r.Problem switch
        {
            null => silent ? null : $"Downloading {r.Name}",
            AddProblem.AlreadyExists => "Since the torrent already exists they were merged.",
            AddProblem.WrongMagnet => "This magnet link could not be added",
            AddProblem.WrongFile => "Can't add file. Please select a correct torrent file.",
            AddProblem.MissingFile => "Can't open the file. It may have been moved or deleted.",
            AddProblem.WrongLink => "Can't add link. It doesn't lead to a torrent file.",
            AddProblem.LinkFailed => "Can't download the torrent file. Check the link and your internet connection.",
            _ => null
        };
        if (text != null) ShowMessage(text);
    }

    /* In front of the list */

    public void ShowMessage(string text, double seconds = MessageBar.Time) => messages.Show(text, seconds);

    public void Show(Dialog dialog)
    {
        SetZIndex(dialog, 2);
        dialog.ShowIn(this);
    }

    public void Ask(string title, string text, string confirm, Action action) =>
        Show(new Dialog(title, new UIElement[] { Ui.Text(text, 16, null, 8) }, confirm, () => { action(); return true; }));

    public void ChooseFolder(string title, string current, Action<string> action)
    {
        if (Shell.PickFolder(Window, title, current) is not { } path) return;
        /* Asked now, and not when the first download fails */
        if (!Shell.CanWrite(path)) ShowMessage("Nothing can be saved in this folder. Please choose another one.");
        else action(path);
    }

    private void ShowOverlay(string title, UIElement page)
    {
        CloseOverlay();
        overlay = new OverlayPage(title, page, CloseOverlay);
        SetRow(overlay, 1);
        Children.Add(overlay);
        /* What is behind it can't be reached with the keyboard or a screen reader either */
        body.Visibility = Visibility.Hidden;
        UpdateBar();
    }

    private void CloseOverlay()
    {
        if (overlay == null) return;
        Children.Remove(overlay);
        overlay = null;
        settingsPage = null;
        body.Visibility = Visibility.Visible;
        UpdateBar();
    }

    private void ToggleSettings()
    {
        if (settingsPage != null) { CloseOverlay(); return; }
        var page = new SettingsPage(engine, this);
        ShowOverlay("Settings", page);
        settingsPage = page;
    }

    private void ShowCreatePage() => ShowOverlay("Create torrent", new CreatePage(engine, this) { OnDone = CloseOverlay });

    /// Escape goes one step back, wherever the keyboard focus is
    public bool GoBack()
    {
        if (Children.OfType<Dialog>().LastOrDefault() is { } dialog) dialog.Dismiss();
        else if (overlay != null) CloseOverlay();
        else if (isPaneShown && IsNarrow) SetPane(false, true);
        else return false;
        return true;
    }
}

