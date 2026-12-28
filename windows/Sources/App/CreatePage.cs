using System;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using GreenRoom.Engine;
using Microsoft.Win32;

namespace GreenRoom.UI;

/// Makes a new torrent from a file or a folder
internal sealed class CreatePage : ScrollingPage
{
    private readonly TorrentEngine engine;
    private readonly MainView main;
    private string? source;
    private readonly Field path = new("File or folder to seeding", editable: false), skip = new("Skip files", "Enter filenames separated by \"|\""),
        trackers = new("Tracker URLs", "(Optional) enter one tracker per line in order of priority.", 4), webSeeds = new("Web-seed URLs", "(Optional) one per line", 3),
        comments = new("Comments", "(Optional)");
    private readonly Switch startSeeding = new("Start seeding") { IsOn = true }, isPrivate = new("Private torrent");
    private readonly TextButton pieceSize = new("Auto", TextButton.Look.Outlined), version = new("Hybrid", TextButton.Look.Outlined), create;
    private int pieceIndex, versionIndex;
    private readonly TextBlock progress = Ui.Text("", 16, Theme.SecondaryText);
    private bool isBuilding;
    public Action OnDone = () => { };

    public CreatePage(TorrentEngine engine, MainView main) : base(16, 12, 640)
    {
        this.engine = engine;
        this.main = main;
        create = new("Create", TextButton.Look.Filled, Build);
        pieceSize.Run = () => Pick(TorrentCreator.PieceSizes.Select(PieceName).ToArray(), pieceSize, pieceIndex, i => pieceIndex = i);
        version.Run = () => Pick(new[] { "Hybrid", "V1 only", "V2 only" }, version, versionIndex, i => versionIndex = i);
        FrameworkElement Option(string text, Switch control) => Ui.Between(Ui.Text(text), control);
        Add(path);
        Add(Ui.Row(8, new TextButton("Folder", TextButton.Look.Outlined, () => Choose(true)), new TextButton("File", TextButton.Look.Outlined, () => Choose(false))));
        Add(Option("Start seeding", startSeeding));
        Add(Option("Private torrent", isPrivate));
        Add(skip);
        Add(trackers);
        Add(webSeeds);
        var second = Ui.Row(12, Ui.Text("Torrent version", 13, Theme.Primary, bold: true), version);
        Add(Ui.Row(28, Ui.Row(12, Ui.Text("Piece size", 13, Theme.Primary, bold: true), pieceSize), second));
        Add(comments);
        Add(Ui.Between(progress, create));
    }

    private static string PieceName(int kib) => kib == 0 ? "Auto" : kib < 1024 ? $"{kib} KiB" : $"{kib / 1024} MiB";

    private static void Pick(string[] names, TextButton button, int current, Action<int> set) =>
        Menu.Open(button, false, false, names.Select((name, i) => (object)Menu.Item(name, () => { button.Text = name; set(i); }, true, i == current)).ToArray());

    private void Choose(bool folder)
    {
        if (isBuilding) return;
        string? chosen;
        if (folder) chosen = Shell.PickFolder(main.Window, "Choose a folder", source);
        else
        {
            var dialog = new OpenFileDialog { Title = "Choose a file" };
            chosen = dialog.ShowDialog(main.Window) == true ? dialog.FileName : null;
        }
        if (chosen == null) return;
        source = chosen;
        path.Text = chosen;
        path.SetError(null);
    }

    private void Build()
    {
        if (isBuilding) return;
        if (source == null)
        {
            path.SetError("Select a file or folder to seeding first.");
            ScrollToTop();
            return;
        }
        string name = Path.GetFileName(source.TrimEnd('\\'));
        var dialog = new SaveFileDialog
        {
            Title = "Save the .torrent file", Filter = "Torrent files|*.torrent", DefaultExt = ".torrent", AddExtension = true,
            FileName = (name == "" ? "torrent" : name) + ".torrent", InitialDirectory = engine.Settings.TorrentFilesFolder
        };
        if (dialog.ShowDialog(main.Window) != true) return;
        var creator = new TorrentCreator
        {
            Source = source, Target = dialog.FileName, PieceSize = TorrentCreator.PieceSizes[pieceIndex], Version = (TorrentCreator.Kind)versionIndex,
            IsPrivate = isPrivate.IsOn, Comment = comments.Text, Trackers = trackers.Text, WebSeeds = webSeeds.Text, SkipFiles = skip.Text
        };
        bool seed = startSeeding.IsOn;
        isBuilding = true;
        create.IsEnabled = false;
        progress.Set("0%");
        Task.Run(() =>
        {
            int last = 0;
            Exception? error = null;
            try
            {
                creator.Build(percent =>
                {
                    if (percent == last) return;
                    last = percent;
                    Dispatcher.BeginInvoke(new Action(() => { if (isBuilding) progress.Set($"{percent}%"); }));
                });
            }
            catch (Exception e) { error = e; }
            Dispatcher.BeginInvoke(new Action(() => Finished(error, creator, seed)));
        });
    }

    private void Finished(Exception? error, TorrentCreator creator, bool seed)
    {
        isBuilding = false;
        create.IsEnabled = true;
        progress.Set("");
        if (error == null)
        {
            main.ShowMessage($"Torrent saved to {creator.Target}");
            if (seed) engine.AddTorrentFile(creator.Target, Path.GetDirectoryName(creator.Source.TrimEnd('\\')), r => main.Answer(r, true));
            OnDone();
            return;
        }
        switch ((error as TorrentCreator.Failure)?.Problem)
        {
            case TorrentCreator.Problem.WrongTracker: trackers.SetError($"Invalid URL: {error.Message}"); break;
            case TorrentCreator.Problem.WrongWebSeed: webSeeds.SetError($"Invalid URL: {error.Message}"); break;
            default: main.ShowMessage($"Could not create torrent: {error.Message}"); break;
        }
    }
}
