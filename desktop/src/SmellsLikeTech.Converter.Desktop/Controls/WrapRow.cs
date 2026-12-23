using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Foundation;

namespace SmellsLikeTech.Converter.Desktop.Controls;

/// <summary>
/// Fileira de controles que quebra a linha quando não cabe (as escolhas da aba Composição e as legendas do Player).
/// Quem pede <c>VerticalAlignment="Bottom"</c> alinha pela base da linha, ao lado de campos com título.
/// </summary>
internal sealed partial class WrapRow : Panel
{
    public double Spacing { get; set; } = 6;

    protected override Size MeasureOverride(Size available)
    {
        double x = 0, y = 0, line = 0, width = 0;
        foreach (var child in Children)
        {
            child.Measure(new Size(available.Width, double.PositiveInfinity));
            if (child.Visibility == Visibility.Collapsed) continue;
            var s = child.DesiredSize;
            if (x > 0 && x + s.Width > available.Width) { y += line + Spacing; x = 0; line = 0; }
            x += s.Width + Spacing;
            line = Math.Max(line, s.Height);
            width = Math.Max(width, x - Spacing);
        }
        return new Size(double.IsInfinity(available.Width) ? width : Math.Min(width, available.Width), y + line);
    }

    protected override Size ArrangeOverride(Size final)
    {
        double x = 0, y = 0, line = 0;
        var row = new List<(UIElement Child, double X)>();
        void Place()
        {
            foreach (var (child, left) in row)
            {
                var size = child.DesiredSize;
                var bottom = child is FrameworkElement { VerticalAlignment: VerticalAlignment.Bottom };
                child.Arrange(new Rect(left, bottom ? y + line - size.Height : y, size.Width, size.Height));
            }
            row.Clear();
        }
        foreach (var child in Children)
        {
            var s = child.DesiredSize;
            if (child.Visibility == Visibility.Collapsed) { child.Arrange(new Rect(0, 0, 0, 0)); continue; }
            if (x > 0 && x + s.Width > final.Width) { Place(); y += line + Spacing; x = 0; line = 0; }
            row.Add((child, x));
            x += s.Width + Spacing;
            line = Math.Max(line, s.Height);
        }
        Place();
        return final;
    }
}
