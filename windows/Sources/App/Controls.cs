using System;
using System.Collections.Generic;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Automation.Peers;
using System.Windows.Automation.Provider;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;

namespace GreenRoom.UI;

/// Common parts of all buttons. They draw themselves
internal abstract class BaseButton : ButtonBase
{
    public Action Run = () => { };

    protected BaseButton()
    {
        FocusVisualStyle = null;
        Click += (_, _) => Clicked();
        foreach (var p in new[] { IsMouseOverProperty, IsPressedProperty, IsEnabledProperty, IsKeyboardFocusedProperty })
            System.ComponentModel.DependencyPropertyDescriptor.FromProperty(p, typeof(BaseButton)).AddValueChanged(this, Redraw);
    }

    private static void Redraw(object? sender, EventArgs e) => ((UIElement)sender!).InvalidateVisual();
    protected virtual void Clicked() => Run();

    public void Describe(string text)
    {
        if (AutomationProperties.GetName(this) == text) return;
        AutomationProperties.SetName(this, text);
        ToolTip = text;
    }

    protected virtual bool? Toggle => null;
    protected virtual bool HasToggle => false;
    protected double Dpi => VisualTreeHelper.GetDpi(this).PixelsPerDip;
    protected Brush Tint(Brush color) => IsEnabled ? color : Theme.Disabled;

    protected static void Fill(DrawingContext dc, Rect r, double radius, Brush color, double opacity = 1)
    {
        if (opacity < 1) dc.PushOpacity(opacity);
        dc.DrawRoundedRectangle(color, null, r, radius, radius);
        if (opacity < 1) dc.Pop();
    }

    /// Lighter under the mouse, and more so while pressed
    protected void Glow(DrawingContext dc, Rect r, double radius, Brush color)
    {
        if (IsPressed || (IsMouseOver && IsEnabled)) Fill(dc, r, radius, color, IsPressed ? 0.25 : 0.12);
    }

    /// Clicks count everywhere in it, also between the lines
    protected void Begin(DrawingContext dc) => dc.DrawRectangle(Brushes.Transparent, null, new Rect(RenderSize));

    /// Only for those who use the keyboard
    protected void FocusRing(DrawingContext dc, Rect r, double radius)
    {
        if (IsKeyboardFocused && InputManager.Current.MostRecentInputDevice is KeyboardDevice)
            dc.DrawRoundedRectangle(null, new Pen(Theme.Primary, 2), r, radius, radius);
    }

    protected override AutomationPeer OnCreateAutomationPeer() => new Peer(this);

    /// For screen readers
    private sealed class Peer : FrameworkElementAutomationPeer, IInvokeProvider, IToggleProvider
    {
        private readonly BaseButton button;
        public Peer(BaseButton owner) : base(owner) => button = owner;
        protected override AutomationControlType GetAutomationControlTypeCore() => button.HasToggle ? AutomationControlType.CheckBox : AutomationControlType.Button;
        protected override string GetClassNameCore() => button.GetType().Name;
        public override object GetPattern(PatternInterface pattern) =>
            pattern == (button.HasToggle ? PatternInterface.Toggle : PatternInterface.Invoke) ? this : base.GetPattern(pattern);
        public void Invoke() { if (button.IsEnabled) button.Dispatcher.BeginInvoke(new Action(button.OnClick)); }
        void IToggleProvider.Toggle() => Invoke();
        public ToggleState ToggleState => button.Toggle switch { true => ToggleState.On, false => ToggleState.Off, _ => ToggleState.Indeterminate };
    }
}

internal sealed class IconButton : BaseButton
{
    private string icon;
    private double iconSize;
    public string Icon { get => icon; set { if (icon != value) { icon = value; InvalidateVisual(); } } }
    public double IconSize { get => iconSize; set { if (iconSize != value) { iconSize = value; InvalidateVisual(); } } }
    public Brush Color = Theme.Primary, Tone = Theme.SecondaryContainer;
    /// With a round background
    public bool IsTonal;
    public double? Corner;

    public IconButton(string icon, string description, double size = 48, Action? run = null)
    {
        this.icon = icon;
        iconSize = 24;
        Width = Height = size;
        if (run != null) Run = run;
        Describe(description);
    }

    protected override void OnRender(DrawingContext dc)
    {
        Begin(dc);
        double w = RenderSize.Width, h = RenderSize.Height, side = Math.Min(w, h);
        var area = new Rect((w - side) / 2, (h - side) / 2, side, side);
        double radius = Corner ?? side / 2;
        if (IsTonal) Fill(dc, area, radius, Tone);
        var inner = Rect.Inflate(area, -4, -4);
        Glow(dc, IsTonal ? area : inner, radius, Color);
        UI.Icon.Draw(dc, icon, new((w - iconSize) / 2, (h - iconSize) / 2, iconSize, iconSize), Tint(Color));
        FocusRing(dc, inner, radius);
    }
}

/// The box of Android, optionally with a text next to it. Null is the middle state
internal sealed class Box : BaseButton
{
    private bool? state = false;
    private string text;
    public double TextSize = 16;
    public Brush Color = Theme.Primary, TextColor = Theme.Primary;
    public bool Bold = true;
    /// From the left edge to the middle of the box
    public double BoxCenter = 24;
    public Action<bool> OnChange = _ => { };

    public Box(string text = "")
    {
        this.text = text;
        if (text != "") AutomationProperties.SetName(this, text);
    }

    public bool? State { get => state; set { if (state != value) { state = value; InvalidateVisual(); } } }
    public string Text { set { if (text != value) { text = value; InvalidateMeasure(); InvalidateVisual(); } } }
    protected override bool? Toggle => state;
    protected override bool HasToggle => true;

    protected override void Clicked()
    {
        /* From the middle state too */
        State = state != true;
        OnChange(state == true);
    }

    protected override Size MeasureOverride(Size available) =>
        new(text == "" ? 48 : BoxCenter + 18 + Math.Ceiling(Ui.Width(text, TextSize, Bold)) + 6, double.IsInfinity(available.Height) ? 40 : Math.Min(40, available.Height));

    protected override void OnRender(DrawingContext dc)
    {
        Begin(dc);
        var tint = Tint(Color);
        double middle = Math.Round(RenderSize.Height / 2);
        var box = new Rect(BoxCenter - 9, middle - 9, 18, 18);
        Glow(dc, Rect.Inflate(box, 8, 8), 17, tint);
        if (state == false) dc.DrawRoundedRectangle(null, new Pen(tint, 2), Rect.Inflate(box, -1, -1), 2, 2);
        else
        {
            Fill(dc, box, 2, tint);
            var pen = new Pen(Theme.OnPrimary, 2);
            if (state == true)
            {
                dc.DrawLine(pen, new(box.X + 4, middle + 0.5), new(box.X + 7.5, middle + 4));
                dc.DrawLine(pen, new(box.X + 7.5 - 0.7, middle + 4.6), new(box.X + 14, middle - 3.5));
            }
            else dc.DrawLine(pen, new(box.X + 4, middle), new(box.Right - 4, middle));
        }
        if (text != "")
        {
            var t = Ui.Format(text, TextSize, Tint(TextColor), Bold, Dpi);
            dc.DrawText(t, new(BoxCenter + 18, middle - t.Height / 2));
        }
        FocusRing(dc, Rect.Inflate(box, 4, 4), 4);
    }
}

/// The switch of Android
internal sealed class Switch : BaseButton
{
    private bool isOn;
    public Action<bool> OnChange = _ => { };

    public Switch(string description)
    {
        AutomationProperties.SetName(this, description);
        Width = 52;
        Height = 32;
    }

    public bool IsOn { get => isOn; set { if (isOn != value) { isOn = value; InvalidateVisual(); } } }
    protected override bool? Toggle => isOn;
    protected override bool HasToggle => true;
    protected override void Clicked() { IsOn = !isOn; OnChange(isOn); }

    protected override void OnRender(DrawingContext dc)
    {
        Begin(dc);
        var track = new Rect(0, 0, 52, 32);
        if (isOn)
        {
            Fill(dc, track, 16, Theme.Primary);
            Fill(dc, new(24, 4, 24, 24), 12, Theme.OnPrimary);
        }
        else
        {
            dc.DrawRoundedRectangle(Theme.Raised, new Pen(Theme.Outline, 2), Rect.Inflate(track, -1, -1), 15, 15);
            Fill(dc, new(8, 8, 16, 16), 8, Theme.Outline);
        }
        FocusRing(dc, Rect.Inflate(track, 3, 3), 19);
    }
}

internal sealed class TextButton : BaseButton
{
    public enum Look { Plain, Outlined, Filled, Link }
    private readonly Look look;
    private readonly double size;
    private string text;
    public string Text
    {
        get => text;
        set
        {
            if (text == value) return;
            text = value;
            AutomationProperties.SetName(this, value);
            InvalidateMeasure();
            InvalidateVisual();
        }
    }

    public TextButton(string text, Look look = Look.Plain, Action? run = null, double size = 14)
    {
        this.text = text;
        this.look = look;
        this.size = size;
        if (run != null) Run = run;
        if (look == Look.Link) Cursor = Cursors.Hand;
        HorizontalAlignment = HorizontalAlignment.Left;
        AutomationProperties.SetName(this, text);
    }

    private FormattedText Words(Brush color)
    {
        var t = Ui.Format(text, size, color, look != Look.Link, Dpi);
        if (look == Look.Link) t.SetTextDecorations(TextDecorations.Underline);
        return t;
    }

    protected override Size MeasureOverride(Size available)
    {
        var t = Words(Brushes.Black);
        return look == Look.Link ? new(Math.Ceiling(t.Width), Math.Ceiling(t.Height) + 4) : new(Math.Ceiling(t.Width) + (look == Look.Plain ? 24 : 48), 40);
    }

    protected override void OnRender(DrawingContext dc)
    {
        Begin(dc);
        double w = RenderSize.Width, h = RenderSize.Height;
        var area = new Rect(0.5, 0.5, Math.Max(0, w - 1), Math.Max(0, h - 1));
        double radius = area.Height / 2;
        if (look == Look.Filled) Fill(dc, area, radius, IsEnabled ? Theme.Primary : Theme.Raised);
        if (look != Look.Link) Glow(dc, area, radius, look == Look.Filled ? Theme.OnPrimary : Theme.Primary);
        if (look == Look.Outlined) dc.DrawRoundedRectangle(null, new Pen(Theme.Outline, 1), area, radius, radius);
        var t = Words(Tint(look == Look.Filled ? Theme.OnPrimary : Theme.Primary));
        dc.DrawText(t, new(look == Look.Link ? 0 : (w - t.Width) / 2, (h - t.Height) / 2));
        FocusRing(dc, Rect.Inflate(area, look == Look.Link ? 2 : -1, look == Look.Link ? 0 : -1), look == Look.Link ? 3 : radius);
    }
}

/// One line that is cut in the middle if it's too long, so that the end of a file name stays visible
internal sealed class MiddleText : FrameworkElement
{
    private string text = "";
    private double size;
    private readonly Brush color;
    public MiddleText(double size, Brush? color = null) { this.size = size; this.color = color ?? Theme.Text; }
    public string Text
    {
        set
        {
            if (text == value) return;
            text = value;
            ToolTip = value;
            InvalidateVisual();
        }
    }
    public double TextSize { set { if (size != value) { size = value; InvalidateVisual(); } } }

    protected override void OnRender(DrawingContext dc)
    {
        double w = RenderSize.Width, dpi = VisualTreeHelper.GetDpi(this).PixelsPerDip;
        dc.DrawRectangle(Brushes.Transparent, null, new Rect(RenderSize));
        if (w <= 0 || text == "") return;
        /* Nobody reads a name of thousands of letters, and measuring it takes long */
        string s = text.Length > 600 ? text.Substring(0, 300) + "…" + text.Substring(text.Length - 299) : text;
        var t = Ui.Format(s, size, color, false, dpi);
        if (t.Width > w)
        {
            int low = 0, high = s.Length - 1;
            string Cut(int n) => s.Substring(0, (n + 1) / 2).TrimEnd() + "…" + s.Substring(s.Length - n / 2).TrimStart();
            while (low < high)
            {
                int n = (low + high + 1) / 2;
                if (Ui.Format(Cut(n), size, color, false, dpi).Width <= w) low = n; else high = n - 1;
            }
            t = Ui.Format(Cut(low), size, color, false, dpi);
        }
        dc.DrawText(t, new(0, (RenderSize.Height - t.Height) / 2));
    }
}

/// The progress bar
internal sealed class SegmentedProgress : FrameworkElement
{
    /// Idle: paused, queued or stalled, darker, and nothing moves. Waiting: on, but nothing arrives at the moment, and nothing moves.
    /// Active: data arrives. Searching: working, but it isn't known how far
    public enum Mode { Idle, Waiting, Active, Searching, Complete }
    private const int Pulse = 4;
    private Mode mode;
    private double progress;

    public void Set(Mode newMode, double value)
    {
        value = Math.Max(0, Math.Min(1, value));
        if (mode == newMode && progress == value) return;
        mode = newMode;
        progress = value;
        InvalidateVisual();
    }

    private static int Lit(int count, double progress, bool complete) => complete ? count : Math.Max(0, Math.Min(count - 1, (int)(progress * count)));

    protected override void OnRender(DrawingContext dc)
    {
        const double gap = 2.5;
        double w = RenderSize.Width, scale = VisualTreeHelper.GetDpi(this).DpiScaleX;
        int count = Math.Max(2, (int)((w + gap) / 10));
        /* Spread the rest of the width, so that the bar always ends at the edge */
        double step = (w + gap) / count;
        int lit = Lit(count, progress, mode == Mode.Complete);
        bool animate = mode is Mode.Active or Mode.Searching && Ticker.IsAnimationAllowed;
        int frame = Ticker.Progress.Frame, range = mode == Mode.Searching ? count : lit;
        int head = frame % (range + Pulse * 3);
        bool isFlash = frame % 4 < 2;
        for (int i = 0; i < count; i++)
        {
            bool isPulse = animate && i <= head && i > head - Pulse;
            Brush color = mode == Mode.Searching ? isPulse ? Theme.SegmentNeon : Theme.SegmentOff
                : i > lit || (i == lit && !(mode == Mode.Active && animate && isFlash)) ? Theme.SegmentOff
                : i == lit ? Theme.SegmentNeon /* The leading end */
                : mode == Mode.Idle ? Theme.SegmentIdle
                : isPulse ? Theme.SegmentNeon : Theme.SegmentLit;
            double left = Math.Round(i * step * scale) / scale, right = Math.Round(((i + 1) * step - gap) * scale) / scale;
            dc.DrawRectangle(color, null, new(left, 0, Math.Max(0, right - left), RenderSize.Height));
        }
        if (animate) Ticker.Progress.DrawAgain(this);
    }
}

/// Only where something is really loading
internal sealed class DaisyWheel : FrameworkElement
{
    public DaisyWheel() { Width = Height = 48; }

    protected override void OnRender(DrawingContext dc)
    {
        double radius = Math.Min(RenderSize.Width, RenderSize.Height) / 2;
        int head = Ticker.Wheel.Frame % 12;
        var pen = new Pen(Theme.Primary, radius * 0.17) { StartLineCap = PenLineCap.Round, EndLineCap = PenLineCap.Round };
        for (int i = 0; i < 12; i++)
        {
            dc.PushOpacity(Math.Max(40, 255 - (head - i + 12) % 12 * 24) / 255.0);
            dc.PushTransform(new RotateTransform(30 * i, radius, radius));
            dc.DrawLine(pen, new(radius, radius * 0.5), new(radius, radius * 0.1));
            dc.Pop();
            dc.Pop();
        }
        if (Ticker.IsAnimationAllowed) Ticker.Wheel.DrawAgain(this);
    }
}

/// What a list shows while it's empty
internal sealed class Placeholder : StackPanel
{
    private readonly TextBlock label = Ui.Text("", 16, Theme.SecondaryText, 3);
    public Placeholder()
    {
        VerticalAlignment = VerticalAlignment.Center;
        IsHitTestVisible = false;
        label.TextAlignment = TextAlignment.Center;
        label.Margin = new(16, 16, 16, 24);
        Children.Add(new Picture("logo", 64, Theme.Logo) { HorizontalAlignment = HorizontalAlignment.Center });
        Children.Add(label);
    }
    public void Set(string text) => label.Set(text);
}

/// Places its children itself, like the other versions do it
internal abstract class FreeLayout : Panel
{
    private readonly Dictionary<UIElement, Rect> places = new();
    private Size measured;

    protected abstract void Place(double w, double h);
    protected void Put(UIElement e, double x, double y, double w, double h) => places[e] = new(x, y, Math.Max(0, w), Math.Max(0, h));
    protected void Add(params UIElement[] items) { foreach (var i in items) Children.Add(i); }

    protected override Size MeasureOverride(Size available)
    {
        measured = new(double.IsInfinity(available.Width) ? 0 : available.Width, double.IsInfinity(available.Height) ? 0 : available.Height);
        Place(measured.Width, measured.Height);
        foreach (UIElement e in Children) if (places.TryGetValue(e, out var r)) e.Measure(r.Size);
        return measured;
    }

    protected override Size ArrangeOverride(Size size)
    {
        if (size != measured) MeasureOverride(size);
        foreach (UIElement e in Children) if (places.TryGetValue(e, out var r)) e.Arrange(r);
        return size;
    }
}

/// Menus in the colors of the app
internal static class Menu
{
    public static MenuItem Item(string title, Action run, bool enabled = true, bool isChecked = false, string? icon = null)
    {
        var item = new MenuItem { Header = title, IsEnabled = enabled, IsChecked = isChecked, Icon = icon == null ? null : new Picture(icon, 18) };
        item.Click += (_, _) => run();
        return item;
    }

    public static MenuItem Sub(string title, bool enabled, IEnumerable<MenuItem> items)
    {
        var sub = new MenuItem { Header = title, IsEnabled = enabled };
        foreach (var i in items) sub.Items.Add(i);
        return sub;
    }

    public static ContextMenu Make(params object[] items)
    {
        var menu = new ContextMenu();
        foreach (var i in items) menu.Items.Add(i);
        return menu;
    }

    /// Below the button or above it, at its left or right edge
    public static void Open(UIElement button, bool right, bool above, params object[] items)
    {
        var menu = Make(items);
        menu.PlacementTarget = button;
        menu.Placement = PlacementMode.Custom;
        menu.CustomPopupPlacementCallback = (popup, target, _) =>
            new[] { new CustomPopupPlacement(new(right ? target.Width - popup.Width : 0, above ? -popup.Height - 4 : target.Height), PopupPrimaryAxis.Horizontal) };
        menu.IsOpen = true;
    }
}
