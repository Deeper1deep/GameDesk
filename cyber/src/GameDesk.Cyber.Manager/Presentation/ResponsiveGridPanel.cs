using System.Windows;
using System.Windows.Controls;

namespace GameDesk.Cyber.Manager.Presentation;

/// <summary>
/// Lays children out in equal-width columns. The column count is derived from the width that is actually
/// available, so device cards grow and shrink with the window instead of leaving a blank strip at the edge.
/// Because it arranges in the panel's own coordinate space, it mirrors correctly under RightToLeft.
/// </summary>
public sealed class ResponsiveGridPanel : Panel
{
    public static readonly DependencyProperty MinItemWidthProperty = DependencyProperty.Register(
        nameof(MinItemWidth), typeof(double), typeof(ResponsiveGridPanel),
        new FrameworkPropertyMetadata(250d, FrameworkPropertyMetadataOptions.AffectsMeasure));

    public static readonly DependencyProperty GapProperty = DependencyProperty.Register(
        nameof(Gap), typeof(double), typeof(ResponsiveGridPanel),
        new FrameworkPropertyMetadata(16d, FrameworkPropertyMetadataOptions.AffectsMeasure));

    public double MinItemWidth
    {
        get => (double)GetValue(MinItemWidthProperty);
        set => SetValue(MinItemWidthProperty, value);
    }

    public double Gap
    {
        get => (double)GetValue(GapProperty);
        set => SetValue(GapProperty, value);
    }

    private (int Columns, double ItemWidth) Resolve(double availableWidth)
    {
        var width = double.IsInfinity(availableWidth) || availableWidth <= 0
            ? MinItemWidth
            : availableWidth;
        var columns = Math.Max(1, (int)Math.Floor((width + Gap) / (MinItemWidth + Gap)));
        var itemWidth = Math.Max(1, (width - Gap * (columns - 1)) / columns);
        return (columns, itemWidth);
    }

    protected override Size MeasureOverride(Size availableSize)
    {
        var (columns, itemWidth) = Resolve(availableSize.Width);
        var totalHeight = 0d;
        var rowHeight = 0d;
        var column = 0;
        var rows = 0;

        foreach (UIElement child in InternalChildren)
        {
            child.Measure(new Size(itemWidth, double.PositiveInfinity));
            rowHeight = Math.Max(rowHeight, child.DesiredSize.Height);
            column++;
            if (column == columns)
            {
                totalHeight += rowHeight;
                rows++;
                rowHeight = 0;
                column = 0;
            }
        }

        if (column > 0)
        {
            totalHeight += rowHeight;
            rows++;
        }

        totalHeight += Math.Max(0, rows - 1) * Gap;
        var width = double.IsInfinity(availableSize.Width) ? itemWidth * columns + Gap * (columns - 1) : availableSize.Width;
        return new Size(width, totalHeight);
    }

    protected override Size ArrangeOverride(Size finalSize)
    {
        var (columns, itemWidth) = Resolve(finalSize.Width);
        var y = 0d;
        var column = 0;
        var rowStart = 0;
        var children = InternalChildren;

        for (var index = 0; index < children.Count; index++)
        {
            column++;
            var isRowEnd = column == columns || index == children.Count - 1;
            if (!isRowEnd)
                continue;

            var rowHeight = 0d;
            for (var i = rowStart; i <= index; i++)
                rowHeight = Math.Max(rowHeight, children[i].DesiredSize.Height);

            for (var i = rowStart; i <= index; i++)
            {
                var x = (i - rowStart) * (itemWidth + Gap);
                children[i].Arrange(new Rect(x, y, itemWidth, rowHeight));
            }

            y += rowHeight + Gap;
            rowStart = index + 1;
            column = 0;
        }

        return finalSize;
    }
}
