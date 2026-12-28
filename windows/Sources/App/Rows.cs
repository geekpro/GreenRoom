using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;

namespace GreenRoom.UI;

/// A list whose rows are updated in place, so nothing flickers and the position stays. Only the visible ones exist
internal sealed class Rows<TItem, TCell> : ScrollViewer where TItem : class where TCell : FrameworkElement
{
    private sealed class Surface : Panel
    {
        public Rows<TItem, TCell> List = null!;

        protected override Size MeasureOverride(Size available)
        {
            List.Measure(available.Width);
            foreach (var r in List.shown) r.Value.Measure(new(available.Width, List.HeightOf(r.Key)));
            return new(0, List.tops[List.tops.Length - 1] + (List.items.Length > 0 ? List.BottomSpace : 0));
        }

        protected override Size ArrangeOverride(Size size)
        {
            foreach (var r in List.shown) r.Value.Arrange(new(0, List.tops[r.Key], size.Width, List.HeightOf(r.Key)));
            return size;
        }

        protected override void OnRender(DrawingContext dc) => dc.DrawRectangle(Brushes.Transparent, null, new Rect(RenderSize));
    }

    private readonly Surface surface = new();
    private readonly Func<TItem, string> id;
    private readonly Func<TItem, double, double> height;
    private readonly Func<TCell> make;
    private readonly Action<TCell, TItem> configure;
    private readonly Dictionary<int, TCell> shown = new();
    private readonly Stack<TCell> spare = new();
    private TItem[] items = Array.Empty<TItem>();
    private double[] tops = { 0 };
    private double width;
    private int pressed = -1;
    /// Empty space after the last row
    public double BottomSpace;
    public Action<TItem> OnClick = _ => { }, OnDoubleClick = _ => { };
    public Func<TItem, ContextMenu?> MenuFor = _ => null;

    public Rows(Func<TItem, string> id, Func<TItem, double, double> height, Func<TCell> make, Action<TCell, TItem> configure)
    {
        this.id = id;
        this.height = height;
        this.make = make;
        this.configure = configure;
        surface.List = this;
        Content = surface;
        Focusable = false;
        VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
        HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled;
        ScrollChanged += (_, e) => { if (e.VerticalChange != 0 || e.ViewportHeightChange != 0) surface.InvalidateMeasure(); };
        surface.MouseLeftButtonDown += (_, e) => pressed = e.ClickCount == 1 || e.ClickCount == 2 ? At(e) * 2 + e.ClickCount - 1 : -1;
        surface.MouseLeftButtonUp += (_, e) =>
        {
            int row = At(e), before = pressed;
            pressed = -1;
            if (row < 0 || before < 0 || before / 2 != row) return;
            if (before % 2 == 0) OnClick(items[row]); else OnDoubleClick(items[row]);
        };
        surface.MouseLeave += (_, _) => pressed = -1;
        surface.MouseRightButtonUp += (_, e) =>
        {
            int row = At(e);
            if (row < 0 || MenuFor(items[row]) is not { } menu) return;
            menu.PlacementTarget = surface;
            menu.IsOpen = true;
            e.Handled = true;
        };
    }

    private int At(MouseEventArgs e) => At(e.GetPosition(surface).Y);

    private int At(double y)
    {
        if (y < 0 || y >= tops[items.Length]) return -1;
        int i = Array.BinarySearch(tops, 0, items.Length + 1, y);
        return i >= 0 ? i : ~i - 1;
    }

    private double HeightOf(int i) => tops[i + 1] - tops[i];

    private double[] Tops(TItem[] list, double w)
    {
        var t = new double[list.Length + 1];
        for (int i = 0; i < list.Length; i++) t[i + 1] = t[i] + Math.Max(1, Math.Round(height(list[i], w)));
        return t;
    }

    /// Which rows can be seen
    private void Measure(double w)
    {
        if (w != width) { width = w; tops = Tops(items, w); }
        double from = VerticalOffset, view = ViewportHeight > 0 ? ViewportHeight : 2000;
        int first = items.Length == 0 ? 0 : Math.Max(0, At(Math.Min(from, tops[items.Length] - 1))), last = first;
        while (last < items.Length && tops[last] < from + view) last++;
        foreach (int i in shown.Keys.Where(k => k < first || k >= last).ToArray())
        {
            surface.Children.Remove(shown[i]);
            spare.Push(shown[i]);
            shown.Remove(i);
        }
        for (int i = first; i < last; i++)
        {
            if (shown.ContainsKey(i)) continue;
            var cell = spare.Count > 0 ? spare.Pop() : make();
            shown[i] = cell;
            surface.Children.Add(cell);
            configure(cell, items[i]);
        }
    }

    public void Update(IEnumerable<TItem> list)
    {
        var old = items;
        items = list.ToArray();
        bool isSame = old.Length == items.Length;
        for (int i = 0; isSame && i < old.Length; i++) isSame = id(old[i]) == id(items[i]);
        if (width > 0)
        {
            var before = tops;
            tops = Tops(items, width);
            if (!before.SequenceEqual(tops)) surface.InvalidateMeasure();
        }
        if (!isSame) { Clear(); return; }
        foreach (var r in shown) if (!old[r.Key].Equals(items[r.Key])) configure(r.Value, items[r.Key]);
    }

    /// When something else than the items changed, e.g. a highlight
    public void Refresh() { foreach (var r in shown) configure(r.Value, items[r.Key]); }

    public void Rebuild()
    {
        if (width > 0) tops = Tops(items, width);
        Clear();
    }

    private void Clear()
    {
        foreach (var cell in shown.Values) { surface.Children.Remove(cell); spare.Push(cell); }
        shown.Clear();
        surface.InvalidateMeasure();
    }
}
