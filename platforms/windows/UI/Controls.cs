using Microsoft.UI;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Foundation;
using Windows.UI;
using BiliMusic.Core;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    private static double Token(string key) => (double)Application.Current.Resources[key];
    private static SolidColorBrush Paint(string key) => (SolidColorBrush)Application.Current.Resources[key];
    private SolidColorBrush Accent => Paint(root.ActualTheme == ElementTheme.Dark ? "ColorNightAction" : "ColorAction");

    private static T Mark<T>(T view, string id, string? label = null) where T : FrameworkElement
    {
        AutomationProperties.SetAutomationId(view, id);
        if (view is Panel)
            AutomationProperties.SetAccessibilityView(view, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Content);
        if (!string.IsNullOrEmpty(label)) AutomationProperties.SetName(view, label);
        return view;
    }

    private static TextBlock Text(string value, double size = 14, bool bold = false, bool subtle = false)
        => new()
        {
            Text = value, FontSize = size, FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal,
            TextWrapping = TextWrapping.Wrap, Opacity = subtle ? .72 : 1, VerticalAlignment = VerticalAlignment.Center
        };

    private static TextBlock Single(string value, double size = 14, bool bold = false, bool subtle = false)
    {
        var text = Text(value, size, bold, subtle);
        text.TextWrapping = TextWrapping.NoWrap;
        text.TextTrimming = TextTrimming.CharacterEllipsis;
        return text;
    }

    private static StackPanel Stack(double spacing = 12, params UIElement[] children)
    {
        var panel = new StackPanel { Spacing = spacing, VerticalAlignment = VerticalAlignment.Center };
        foreach (var child in children) panel.Children.Add(child);
        return panel;
    }

    private static StackPanel Row(params UIElement[] children)
    {
        var row = Stack(6, children);
        row.Orientation = Orientation.Horizontal;
        return row;
    }

    private static Grid Strip(int stretch, params UIElement[] children)
    {
        var grid = new Grid { ColumnSpacing = 8, VerticalAlignment = VerticalAlignment.Center };
        for (int i = 0; i < children.Length; ++i)
        {
            grid.ColumnDefinitions.Add(new ColumnDefinition
                { Width = i == stretch ? new GridLength(1, GridUnitType.Star) : GridLength.Auto });
            Grid.SetColumn((FrameworkElement)children[i], i);
            grid.Children.Add(children[i]);
        }
        return grid;
    }

    private static ScrollViewer Chips(params UIElement[] children) => new()
    {
        HorizontalScrollMode = ScrollMode.Enabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
        VerticalScrollMode = ScrollMode.Disabled, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled,
        Content = Row(children), HorizontalContentAlignment = HorizontalAlignment.Left,
        Padding = new Thickness(0, 0, 0, 6)
    };

    private static StackPanel Caption(string title, string detail) =>
        Stack(4, Single(title, 16, true), Single(detail, 13, subtle: true));

    private static Button Click(string id, object content, string label, Action action, bool flat = false)
    {
        var view = Mark(new Button
        {
            Content = content, MinHeight = 38, Padding = new Thickness(flat ? 5 : 14, 6, flat ? 5 : 14, 6),
            CornerRadius = new CornerRadius(Token("RadiusMedium")),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = content is Panel ? HorizontalAlignment.Stretch : HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center
        }, id, label);
        if (flat)
        {
            view.Background = new SolidColorBrush(Colors.Transparent);
            view.BorderThickness = new Thickness(0);
        }
        view.Click += (_, _) => action();
        return view;
    }

    private Button Pill(string id, string text, Action action, bool active = false)
    {
        var view = Click(id, text, text, action);
        view.CornerRadius = new CornerRadius(20);
        if (active) { view.Foreground = Accent; view.BorderBrush = Accent; }
        AutomationProperties.SetItemStatus(view, active ? "on" : "off");
        return view;
    }

    private Button Icon(string id, string glyph, string label, Action action, bool active = false)
    {
        var icon = new FontIcon { Glyph = glyph, FontSize = 18 };
        var view = Click(id, icon, label, action, true);
        view.MinWidth = 38;
        if (active) icon.Foreground = Accent;
        AutomationProperties.SetItemStatus(view, active ? "on" : "off");
        ToolTipService.SetToolTip(view, label);
        return view;
    }

    private static TextBox Field(string id, string title, string value, Action<string> changed, bool lines = false)
    {
        var field = Mark(new TextBox
        {
            Text = value, PlaceholderText = title, MinHeight = lines ? 116 : 36,
            AcceptsReturn = lines, MaxLength = lines ? 0 : 4096,
            TextWrapping = lines ? TextWrapping.Wrap : TextWrapping.NoWrap,
            IsSpellCheckEnabled = false, MaxHeight = lines ? 280 : 48
        }, id, title);
        field.TextChanged += (_, _) => changed(field.Text);
        return field;
    }

    private static PasswordBox Secret(string id, string title)
        => Mark(new PasswordBox { PlaceholderText = title, MinHeight = 36 }, id, title);

    private static LinearGradientBrush Gradient(string start = "ColorPrimary", string end = "ColorSecondary")
    {
        var gradient = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(1, 1) };
        gradient.GradientStops.Add(new GradientStop { Color = Paint(start).Color, Offset = 0 });
        gradient.GradientStops.Add(new GradientStop { Color = Paint(end).Color, Offset = 1 });
        return gradient;
    }

    private static Grid Art(string? source, double edge = 48)
    {
        var grid = new Grid
        {
            Width = edge, Height = edge, Background = Gradient(),
            CornerRadius = new CornerRadius(Token(edge > 110 ? "RadiusExtraLarge" : "RadiusMedium")),
            VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center
        };
        grid.Children.Add(new FontIcon { Glyph = "\uE8D6", FontSize = edge * .46, Foreground = new SolidColorBrush(Colors.White) });
        if (Uri.TryCreate(source, UriKind.Absolute, out var url) && url.Scheme == "https")
        {
            var image = new BitmapImage { DecodePixelWidth = (int)(edge * 2), UriSource = url };
            grid.Children.Add(new Image { Source = image, Stretch = Stretch.UniformToFill });
        }
        return grid;
    }

    private async Task Confirm(string question, Action action)
    {
        var dialog = new ContentDialog
        {
            Title = question, PrimaryButtonText = "确定", CloseButtonText = "取消",
            XamlRoot = root.XamlRoot, RequestedTheme = root.ActualTheme, DefaultButton = ContentDialogButton.Close
        };
        dialog.Opened += (_, _) =>
        {
            if (dialog.FindName("PrimaryButton") is Button primary) Mark(primary, "confirm", "确定");
        };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary) action();
    }

    private static string TimeLabel(long ms)
    {
        long seconds = Math.Max(0, ms / 1000);
        return $"{seconds / 60}:{seconds % 60:00}";
    }
}
