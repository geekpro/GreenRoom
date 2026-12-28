using System;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Automation.Peers;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

namespace GreenRoom.UI;

/// A question in front of everything in the window
internal sealed class Dialog : Grid
{
    private readonly Action cancel;
    private readonly Func<bool> confirm;
    private readonly UIElement? first;
    private IInputElement? before;

    /// The confirm action returns false to keep the dialog open
    public Dialog(string title, UIElement[] content, string ok, Func<bool> onConfirm, string? no = "Cancel", UIElement? first = null, Action? onCancel = null)
    {
        confirm = onConfirm;
        cancel = onCancel ?? (() => { });
        this.first = first;
        Focusable = true;
        FocusVisualStyle = null;
        KeyboardNavigation.SetTabNavigation(this, KeyboardNavigationMode.Cycle);
        AutomationProperties.SetName(this, title);
        Children.Add(new Border { Background = Brushes.Black, Opacity = 0.6 });
        var column = Ui.Column(14, Ui.Text(title, 22, Theme.Text, 4));
        foreach (FrameworkElement c in content)
        {
            c.Margin = new(0, 14, 0, 0);
            column.Children.Add(c);
        }
        var buttons = no == null ? Ui.Row(8, new TextButton(ok, run: Confirm))
            : Ui.Row(8, new TextButton(no, run: Dismiss), new TextButton(ok, run: Confirm));
        buttons.HorizontalAlignment = HorizontalAlignment.Right;
        buttons.Margin = new(0, 20, 0, 0);
        column.Children.Add(buttons);
        Children.Add(new Border
        {
            Background = Theme.Bar, CornerRadius = new(24), Padding = new(24, 24, 24, 18), Margin = new(16), MaxWidth = 460, MinWidth = 280,
            VerticalAlignment = VerticalAlignment.Center, Child = column
        });
        KeyDown += (_, e) =>
        {
            if (e.Key != Key.Enter) return;
            e.Handled = true;
            Confirm();
        };
    }

    public void ShowIn(Grid window)
    {
        before = Keyboard.FocusedElement;
        SetRowSpan(this, 10);
        window.Children.Add(this);
        Dispatcher.BeginInvoke(DispatcherPriority.Input, new Action(() => (first ?? this).Focus()));
    }

    private void Confirm() { if (Parent != null && confirm()) Close(); }

    /// Cancel, also with Escape
    public void Dismiss()
    {
        Close();
        cancel();
    }

    private void Close()
    {
        (Parent as Grid)?.Children.Remove(this);
        before?.Focus();
    }
}

/// A text field in the look of the app, with a title and a hint
internal sealed class Field : StackPanel
{
    public readonly TextBox Input = new()
    {
        Background = Brushes.Transparent, BorderThickness = new(0), Foreground = Theme.Text, CaretBrush = Theme.Primary, SelectionBrush = Theme.Outline,
        FontFamily = Theme.Font, FontSize = 16, FocusVisualStyle = null
    };
    private readonly Border box = new() { Background = Theme.Card, BorderBrush = Theme.Outline, BorderThickness = new(1), CornerRadius = new(6) };
    private readonly TextBlock hintText;
    private readonly string hint;
    public Action OnChange = () => { };

    public Field(string? title, string hint = "", int lines = 1, bool editable = true)
    {
        this.hint = hint;
        if (title != null) Children.Add(new TextBlock { Text = title, FontSize = 13, FontWeight = FontWeights.SemiBold, Foreground = Theme.Primary, Margin = new(0, 0, 0, 4) });
        Input.IsReadOnly = !editable;
        if (lines == 1)
        {
            box.Height = 40;
            box.Padding = new(8, 0, 8, 0);
            Input.VerticalContentAlignment = VerticalAlignment.Center;
        }
        else
        {
            box.Height = lines * 22 + 14;
            box.Padding = new(5, 5, 1, 5);
            Input.AcceptsReturn = true;
            Input.TextWrapping = TextWrapping.Wrap;
            Input.VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
        }
        box.Child = Input;
        Children.Add(box);
        hintText = Ui.Text(hint, 12, Theme.SecondaryText, 3);
        hintText.Margin = new(0, 4, 0, 0);
        Children.Add(hintText);
        AutomationProperties.SetName(Input, title ?? hint);
        SetError(null);
        Input.TextChanged += (_, _) => { SetError(null); OnChange(); };
        Input.GotKeyboardFocus += (_, _) => { box.BorderBrush = Theme.Primary; if (lines == 1 && editable) Input.SelectAll(); };
        Input.LostKeyboardFocus += (_, _) => { if (box.BorderBrush == Theme.Primary) box.BorderBrush = Theme.Outline; };
    }

    public string Text { get => Input.Text; set => Input.Text = value; }

    public void SetError(string? text)
    {
        hintText.Text = text ?? hint;
        hintText.Foreground = text == null ? Theme.SecondaryText : Theme.Error;
        hintText.Visibility = hintText.Text == "" ? Visibility.Collapsed : Visibility.Visible;
        box.BorderBrush = text != null ? Theme.Error : Input.IsKeyboardFocused ? Theme.Primary : Theme.Outline;
    }
}

/// A short message at the bottom. It stays long enough to be read
internal sealed class MessageBar : Border
{
    public const double Time = 6;
    private readonly TextBlock label = Ui.Text("", 14, Theme.OnMessage, 6);
    private readonly DispatcherTimer hide = new();

    public MessageBar()
    {
        Background = Theme.Message;
        CornerRadius = new(6);
        Padding = new(16, 14, 16, 14);
        Margin = new(16);
        MaxWidth = 560;
        VerticalAlignment = VerticalAlignment.Bottom;
        Visibility = Visibility.Collapsed;
        Child = label;
        AutomationProperties.SetLiveSetting(label, AutomationLiveSetting.Assertive);
        hide.Tick += (_, _) => { hide.Stop(); Visibility = Visibility.Collapsed; };
    }

    public void Show(string text, double seconds = Time)
    {
        label.Text = text;
        Visibility = Visibility.Visible;
        hide.Stop();
        hide.Interval = TimeSpan.FromSeconds(seconds);
        hide.Start();
        UIElementAutomationPeer.CreatePeerForElement(label)?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);
    }
}
