using System;
using System.Collections.Generic;
using System.Windows;
using System.Windows.Media;

namespace GreenRoom.UI;

/// An icon of the Android app, drawn as a shape so that it's sharp in every size and color
internal static class Icon
{
    private static readonly Dictionary<string, (double Size, Geometry Shape)> cache = new();

    public static void Draw(DrawingContext dc, string name, Rect area, Brush color)
    {
        if (!cache.TryGetValue(name, out var icon))
        {
            var (size, shape) = IconShapes.All[name];
            /* F1: overlapping parts are filled too */
            var geometry = Geometry.Parse("F1 " + shape);
            geometry.Freeze();
            cache[name] = icon = (size, geometry);
        }
        dc.PushTransform(new MatrixTransform(area.Width / icon.Size, 0, 0, area.Height / icon.Size, area.X, area.Y));
        dc.DrawGeometry(color, null, icon.Shape);
        dc.Pop();
    }
}

/// The crosshairs
internal static class Logo
{
    /// The drawing area is 72 wide
    public static void Draw(DrawingContext dc, Rect area, Brush color)
    {
        dc.PushTransform(new MatrixTransform(area.Width / 72, 0, 0, area.Height / 72, area.X, area.Y));
        dc.DrawEllipse(null, new Pen(color, 5), new(36, 36), 29.5, 29.5);
        var thin = new Pen(color, 1.7);
        dc.DrawLine(thin, new(16, 36), new(56, 36));
        dc.DrawLine(thin, new(36, 16), new(36, 56));
        for (int i = 0; i < 4; i++)
        {
            var g = new StreamGeometry();
            using (var c = g.Open())
            {
                c.BeginFigure(new(65, 38.5), true, true);
                c.PolyLineTo(new Point[] { new(50.5, 38.5), new(46.75, 36), new(50.5, 33.5), new(65, 33.5) }, false, false);
            }
            dc.PushTransform(new RotateTransform(90 * i, 36, 36));
            dc.DrawGeometry(color, null, g);
            dc.Pop();
        }
        dc.Pop();
    }
}

/// Only a picture. "logo" is the crosshairs
internal sealed class Picture : FrameworkElement
{
    private string icon;
    private readonly Brush color;
    public Picture(string icon, double size, Brush? color = null)
    {
        this.icon = icon;
        this.color = color ?? Theme.Primary;
        Width = Height = size;
        IsHitTestVisible = false;
    }
    public string Shape { set { if (icon != value) { icon = value; InvalidateVisual(); } } }
    protected override void OnRender(DrawingContext dc)
    {
        var area = new Rect(RenderSize);
        if (icon == "logo") Logo.Draw(dc, area, color); else if (icon != "") Icon.Draw(dc, icon, area, color);
    }
}

/// Redraws what moves, about 8 times per second. Only what was just drawn takes part, so hidden or minimized things cost nothing
internal sealed class Ticker
{
    public static readonly Ticker Progress = new(0.125), Wheel = new(0.1);
    private readonly double interval;
    private readonly HashSet<UIElement> views = new();
    private readonly System.Windows.Threading.DispatcherTimer timer;

    private Ticker(double interval)
    {
        this.interval = interval;
        timer = new(System.Windows.Threading.DispatcherPriority.Render) { Interval = TimeSpan.FromSeconds(interval) };
        timer.Tick += (_, _) => Tick();
    }

    /// The switch "Animation effects" of Windows
    public static bool IsAnimationAllowed => SystemParameters.ClientAreaAnimation;

    /// The same rhythm in all tiles
    public int Frame => (int)(Engine.Clock.Now / interval);

    /// Called while drawing
    public void DrawAgain(UIElement view)
    {
        views.Add(view);
        if (!timer.IsEnabled) timer.Start();
    }

    private void Tick()
    {
        /* It waits here until the window can be seen again */
        if (Application.Current?.MainWindow is not { IsVisible: true } w || w.WindowState == WindowState.Minimized) return;
        var now = new List<UIElement>(views);
        views.Clear();
        timer.Stop();
        /* What isn't in the window anymore is forgotten */
        foreach (var view in now) if (view.IsVisible) view.InvalidateVisual();
    }
}
