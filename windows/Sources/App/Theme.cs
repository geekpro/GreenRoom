using System;
using System.Collections.Generic;
using System.Globalization;
using System.Runtime.CompilerServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace GreenRoom.UI;

/// The colors of the Android app: light, dark. A brush changes its color with the UI mode, and everything drawn with it follows
public static class Theme
{
    private static readonly List<(string Name, SolidColorBrush Brush, Color Light, Color Dark)> all = new();

    private static Color Rgb(int v) => Color.FromRgb((byte)(v >> 16), (byte)(v >> 8), (byte)v);

    private static SolidColorBrush Make(int light, int dark, [CallerMemberName] string name = "")
    {
        var brush = new SolidColorBrush(Rgb(dark));
        all.Add((name, brush, Rgb(light), Rgb(dark)));
        return brush;
    }

    public static SolidColorBrush Primary { get; } = Make(0x0B6B2E, 0x00FF41);
    public static SolidColorBrush OnPrimary { get; } = Make(0xFFFFFF, 0x000000);
    public static SolidColorBrush PrimaryContainer { get; } = Make(0xBFE6CC, 0x003D14);
    public static SolidColorBrush OnPrimaryContainer { get; } = Make(0x0B3D1E, 0x7DFF9E);
    public static SolidColorBrush SecondaryContainer { get; } = Make(0xCDEBD7, 0x002E0F);
    public static SolidColorBrush OnSecondaryContainer { get; } = Make(0x0B3D1E, 0x5CFF85);
    public static SolidColorBrush Error { get; } = Make(0xB3261E, 0xFF6B5E);
    public static SolidColorBrush Background { get; } = Make(0xF3FAF4, 0x000000);
    public static SolidColorBrush Text { get; } = Make(0x0B3D1E, 0x5CFF85);
    public static SolidColorBrush SecondaryText { get; } = Make(0x3D6A4C, 0x2EDB5B);
    public static SolidColorBrush Outline { get; } = Make(0x5E9673, 0x1F8A3B);
    public static SolidColorBrush Line { get; } = Make(0xB9D9C4, 0x0F4720);
    public static SolidColorBrush Card { get; } = Make(0xE1F4E7, 0x051109);
    public static SolidColorBrush Bar { get; } = Make(0xD2EEDB, 0x0A1F10);
    public static SolidColorBrush Raised { get; } = Make(0xC6E5D0, 0x0D2614);
    public static SolidColorBrush Message { get; } = Make(0x0B3D1E, 0x5CFF85);
    public static SolidColorBrush OnMessage { get; } = Make(0xE1F4E7, 0x00210A);
    public static SolidColorBrush Highlight { get; } = Make(0xA9DFBB, 0x0F4D24);
    public static SolidColorBrush TabNotSelected { get; } = Make(0x4F8563, 0x1F8A3B);
    public static SolidColorBrush NotEncrypted { get; } = Make(0xCC5200, 0xFF9800);
    public static SolidColorBrush Disabled { get; } = Make(0x7E8C82, 0x8C968C);
    public static SolidColorBrush Logo { get; } = Make(0x1B8A3F, 0x39FF14);
    public static SolidColorBrush SegmentLit { get; } = Make(0x0B6B2E, 0x0B7A29);
    public static SolidColorBrush SegmentIdle { get; } = Make(0x8DB79B, 0x2F5238);
    public static SolidColorBrush SegmentNeon { get; } = Make(0x35D46A, 0x00FF41);
    public static SolidColorBrush SegmentOff { get; } = Make(0xCFE6D7, 0x0D2614);

    public static bool IsDark { get; private set; } = true;

    public static void Set(bool dark)
    {
        IsDark = dark;
        foreach (var (name, brush, light, darkColor) in all)
        {
            brush.Color = dark ? darkColor : light;
            /* For Styles.xaml */
            Application.Current.Resources[$"Theme.{name}"] = brush.CloneCurrentValue();
        }
    }

    public static readonly FontFamily Font = new("Segoe UI");
}

/// Texts, and how large they are
internal static class Ui
{
    public static TextBlock Text(string text, double size = 16, Brush? color = null, int lines = 1, bool bold = false)
    {
        var t = new TextBlock { Text = text, FontSize = size, Foreground = color ?? Theme.Text, TextTrimming = TextTrimming.CharacterEllipsis };
        if (bold) t.FontWeight = FontWeights.SemiBold;
        if (lines == 1) return t;
        t.TextWrapping = TextWrapping.Wrap;
        if (lines > 0) t.MaxHeight = Math.Ceiling(LineHeight(size)) * lines + 1;
        return t;
    }

    public static void Set(this TextBlock t, string text) { if (t.Text != text) t.Text = text; }

    /// A tooltip for what may be cut off
    public static void Tip(this FrameworkElement e, string? text) { if (!Equals(e.ToolTip, text)) e.ToolTip = text; }

    public static double LineHeight(double size) => size * Theme.Font.LineSpacing;

    public static FormattedText Format(string text, double size, Brush color, bool bold = false, double dpi = 1, double maxWidth = 0)
    {
        var f = new FormattedText(text, CultureInfo.CurrentUICulture, FlowDirection.LeftToRight,
            new Typeface(Theme.Font, FontStyles.Normal, bold ? FontWeights.SemiBold : FontWeights.Normal, FontStretches.Normal), size, color, dpi);
        if (maxWidth > 0) f.MaxTextWidth = maxWidth;
        return f;
    }

    public static double Width(string text, double size, bool bold = false) => Format(text, size, Brushes.Black, bold).WidthIncludingTrailingWhitespace;

    public static Border Line() => new() { Height = 1, Background = Theme.Line };

    /// Things next to each other
    public static StackPanel Row(double spacing, params UIElement[] items) => Stack(Orientation.Horizontal, spacing, items);
    public static StackPanel Column(double spacing, params UIElement[] items) => Stack(Orientation.Vertical, spacing, items);

    private static StackPanel Stack(Orientation orientation, double spacing, UIElement[] items)
    {
        var s = new StackPanel { Orientation = orientation };
        foreach (FrameworkElement item in items)
        {
            if (s.Children.Count > 0) item.Margin = orientation == Orientation.Horizontal ? new(spacing, 0, 0, 0) : new(0, spacing, 0, 0);
            if (orientation == Orientation.Horizontal) item.VerticalAlignment = VerticalAlignment.Center;
            s.Children.Add(item);
        }
        return s;
    }

    /// One takes the rest of the width, the other one is at the right edge
    public static DockPanel Between(FrameworkElement left, FrameworkElement right, double gap = 16)
    {
        var d = new DockPanel();
        DockPanel.SetDock(right, Dock.Right);
        right.Margin = new(gap, 0, 0, 0);
        left.VerticalAlignment = right.VerticalAlignment = VerticalAlignment.Center;
        d.Children.Add(right);
        d.Children.Add(left);
        return d;
    }
}
