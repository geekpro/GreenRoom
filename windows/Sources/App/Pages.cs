using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using GreenRoom.Engine;

namespace GreenRoom.UI;

/// Pages that scroll: a column of things
internal class ScrollingPage : ScrollViewer
{
    protected readonly StackPanel Column = new();
    private readonly double spacing;

    protected ScrollingPage(double padding = 16, double spacing = 8, double maxWidth = double.PositiveInfinity)
    {
        this.spacing = spacing;
        Column.Margin = new(padding);
        Column.MaxWidth = maxWidth;
        Content = Column;
        Focusable = false;
        VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
        HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled;
    }

    protected void Add(FrameworkElement view, double? after = null)
    {
        var m = view.Margin;
        view.Margin = new(m.Left, Column.Children.Count == 0 ? 0 : after ?? spacing, m.Right, m.Bottom);
        Column.Children.Add(view);
    }
}

/// A round tile with a title, and optionally a button at the right
internal sealed class Card : Border
{
    public Card(string title, string? icon, FrameworkElement[] content, IconButton? button = null)
    {
        Background = Theme.Card;
        CornerRadius = new(12);
        Padding = new(16);
        var heading = Ui.Text(title, 14, bold: true);
        var column = Ui.Column(8, content.Prepend(icon == null ? heading : Ui.Row(8, new Picture(icon, 20, Theme.Text), heading)).ToArray());
        if (content.Length > 0) content[0].Margin = new(0, 12, 0, 0);
        Child = button == null ? column : Ui.Between(column, button, 12);
    }
}

/// A page over the whole window below the bar, with a title and a way back
internal sealed class OverlayPage : DockPanel
{
    public OverlayPage(string title, UIElement content, Action onBack)
    {
        Background = Theme.Background;
        var heading = Ui.Row(8, new IconButton("arrow_back", "Back", 48, onBack), Ui.Text(title, 22));
        heading.Margin = new(4, 8, 16, 8);
        SetDock(heading, Dock.Top);
        Children.Add(heading);
        Children.Add(content);
    }
}

internal sealed class AboutPage : ScrollingPage
{
    private const string Releases = "https://github.com/geekpro/GreenRoom/releases/latest";

    public AboutPage(Action<string> message) : base(24, 0, 760)
    {
        void Open(string link)
        {
            try { Process.Start(new ProcessStartInfo(link) { UseShellExecute = true }); }
            catch (Exception e) when (e is System.ComponentModel.Win32Exception or FileNotFoundException) { message("No app can open this link"); }
        }
        TextButton Link(string text, string address, double size) => new(text, TextButton.Look.Link, () => Open(address), size);
        void Middle(FrameworkElement view, double after)
        {
            view.HorizontalAlignment = HorizontalAlignment.Center;
            Add(view, after);
        }
        Middle(new Picture("logo", 120, Theme.Logo), 0);
        Middle(Ui.Text(App.Name, 24, Theme.Primary), 16);
        double gap = 8;
        foreach (string text in new[] { $"Version {App.Version}", "A torrent client for Windows", " ", "Concept by James Chisholm", "Built with Claude Code",
                     "Copyright 2026-2027 James Chisholm" })
        {
            Middle(Ui.Text(text, 16, null, 2), gap);
            gap = 6;
        }
        Middle(Link("jameschisholm.com", "https://jameschisholm.com", 16), 6);
        Middle(new TextButton("Source code and official downloads", TextButton.Look.Outlined, () => Open(Releases)), 12);
        Middle(Ui.Text("Support development", 16, Theme.Primary, bold: true), 24);
        Middle(Ui.Text("Send a donation with PayPal or Cash App", 14), 4);
        Middle(new TextButton("PayPal: PayPal@geekpro.com", TextButton.Look.Outlined, () =>
        {
            Shell.Copy("PayPal@geekpro.com");
            message("PayPal address copied. Paste it as the recipient in PayPal.");
        }), 8);
        Middle(new TextButton("Cash App: $geekpro", TextButton.Look.Outlined, () => Open("https://cash.app/$geekpro")), 6);
        Add(Ui.Line(), 24);
        void Paragraph(string text, bool bold = false, double after = 16) => Add(Ui.Text(text, 14, null, 0, bold), after);
        Paragraph("Based on LibreTorrent, licensed under GPLv3", true, 24);
        Paragraph("LibreTorrent: Copyright (C) 2016-2025 Yaroslav Pronin and contributors");
        Add(Link("gitlab.com/proninyaroslav/libretorrent", "https://gitlab.com/proninyaroslav/libretorrent", 14));
        Paragraph("GreenRoom is a modified version of LibreTorrent 4.1.1, changed since December 2026. The authors of LibreTorrent did not make it and do not support it.");
        Paragraph("This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.");
        Paragraph("This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.");
        Add(Link("gnu.org/licenses/gpl-3.0.html", "https://www.gnu.org/licenses/gpl-3.0.html", 14));
        Paragraph($"Uses libtorrent {string.Join(".", TorrentEngine.LibraryVersion.Split('.').Take(3))}, Boost, OpenSSL and libdatachannel");
        Add(Link("libtorrent.org", "https://www.libtorrent.org", 14));
        string licenses = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "Licenses.txt");
        if (File.Exists(licenses)) Add(Link("Licenses of these libraries", licenses, 14));
    }
}
