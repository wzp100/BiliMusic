using BiliMusic.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    // Decorative layers never participate in measuring or hit testing the
    // player. The title, album image and lyric viewport stay stationary.
    private Canvas PlayerBackdrop(Track? track, bool playing)
    {
        var layer = new Canvas { IsHitTestVisible = false, Background = Gradient(), Opacity = .10 };
        Grid.SetRowSpan(layer, 2);
        if (!Uri.TryCreate(track?.CoverUrl, UriKind.Absolute, out var url) || url.Scheme != "https")
            return layer;

        var image = new BitmapImage { DecodePixelWidth = 640, UriSource = url };
        layer.Background = new ImageBrush { ImageSource = image, Stretch = Stretch.UniformToFill, Opacity = .38 };
        var spin = new RotateTransform();
        var disc = new Ellipse
        {
            Fill = new ImageBrush { ImageSource = image, Stretch = Stretch.UniformToFill },
            RenderTransformOrigin = new Windows.Foundation.Point(.5, .5),
            RenderTransform = spin
        };
        layer.Children.Add(disc);
        layer.SizeChanged += (_, args) =>
        {
            var size = args.NewSize;
            layer.Clip = new RectangleGeometry { Rect = new Windows.Foundation.Rect(0, 0, size.Width, size.Height) };
            double edge = Math.Min(size.Width * .95, size.Height * 1.12);
            disc.Width = disc.Height = edge;
            Canvas.SetTop(disc, (size.Height - edge) / 2);
            Canvas.SetLeft(disc, size.Width * .28 - edge / 2);
        };
        if (!playing || !new Windows.UI.ViewManagement.UISettings().AnimationsEnabled) return layer;

        var loop = new Storyboard();
        var rotation = new DoubleAnimation
        {
            From = 0, To = 360, Duration = new Duration(TimeSpan.FromSeconds(34)),
            RepeatBehavior = RepeatBehavior.Forever
        };
        Storyboard.SetTarget(rotation, spin);
        Storyboard.SetTargetProperty(rotation, "Angle");
        loop.Children.Add(rotation);
        void Change(object sender, WindowVisibilityChangedEventArgs args)
        {
            if (args.Visible) loop.Begin();
            else loop.Stop();
        }
        layer.Loaded += (_, _) =>
        {
            VisibilityChanged += Change;
            if (Visible) loop.Begin();
        };
        layer.Unloaded += (_, _) =>
        {
            VisibilityChanged -= Change;
            loop.Stop();
        };
        return layer;
    }
}
