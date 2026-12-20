using System.Globalization;
using System.Windows.Data;

namespace GameDesk.Cyber.Manager.Presentation;

/// <summary>
/// Presentation-only translation of server/API enum values into Arabic labels.
/// The underlying values are never modified: the API keeps receiving the original English identifiers
/// and this class is used purely to decide what the operator sees on screen.
/// </summary>
public static class ArabicLabels
{
    private static readonly Dictionary<string, string> Map = new(StringComparer.OrdinalIgnoreCase)
    {
        // Device states
        ["Online"] = "متاح",
        ["Busy"] = "قيد الاستخدام",
        ["Offline"] = "غير متصل",
        ["Maintenance"] = "صيانة",
        ["PendingApproval"] = "بانتظار الموافقة",
        ["Cleanup stalled"] = "تعذر تنظيف الجهاز",
        ["Cleaning data"] = "جارٍ تنظيف البيانات",

        // Session states
        ["Running"] = "قيد التشغيل",
        ["Paused"] = "متوقفة مؤقتاً",
        ["Ended"] = "منتهية",
        ["Completed"] = "مكتملة",
        ["Cancelled"] = "ملغاة",
        ["Canceled"] = "ملغاة",
        ["Expired"] = "منتهية الصلاحية",

        // Payment methods and invoice states
        ["Cash"] = "نقدي",
        ["Card"] = "بطاقة",
        ["Wallet"] = "محفظة إلكترونية",
        ["Transfer"] = "تحويل",
        ["Paid"] = "مدفوعة",
        ["Refunded"] = "مستردة",
        ["Voided"] = "ملغاة",
        ["Unpaid"] = "غير مدفوعة",

        // Roles
        ["Cashier"] = "كاشير",
        ["Manager"] = "مدير",
        ["Owner"] = "مالك",

        // Release channels and deployments
        ["stable"] = "مستقرة",
        ["beta"] = "تجريبية",
        ["test"] = "اختبارية",
        ["Queued"] = "في الانتظار",
        ["Downloading"] = "جارٍ التنزيل",
        ["Installing"] = "جارٍ التثبيت",
        ["Failed"] = "فشل",
        ["Pending"] = "قيد الانتظار",
    };

    public static string Translate(string? value)
    {
        if (string.IsNullOrWhiteSpace(value))
            return string.Empty;
        return Map.TryGetValue(value.Trim(), out var label) ? label : value;
    }
}

/// <summary>Binding converter: shows the Arabic label for an English API value.</summary>
public sealed class ArabicLabelConverter : IValueConverter
{
    public object Convert(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        ArabicLabels.Translate(value?.ToString());

    public object ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}

/// <summary>Binding converter: bytes to a whole-megabyte number.</summary>
public sealed class MegabytesConverter : IValueConverter
{
    public object Convert(object? value, Type targetType, object? parameter, CultureInfo culture)
    {
        var bytes = value switch
        {
            long l => l,
            int i => i,
            double d => (long)d,
            _ => 0L
        };
        return (bytes / 1_048_576d).ToString("N0", culture);
    }

    public object ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}

/// <summary>Binding converter: shows or hides an element depending on whether an item count is zero.</summary>
public sealed class CountVisibilityConverter : IValueConverter
{
    /// <summary>True: visible when the count is zero (empty state). False: visible when there is at least one item.</summary>
    public bool ShowWhenEmpty { get; set; }

    public object Convert(object? value, Type targetType, object? parameter, CultureInfo culture)
    {
        var count = value is int i ? i : 0;
        var visible = ShowWhenEmpty ? count == 0 : count > 0;
        return visible ? System.Windows.Visibility.Visible : System.Windows.Visibility.Collapsed;
    }

    public object ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}

/// <summary>Binding converter: shows or hides an element depending on whether a bound value is null.</summary>
public sealed class NullVisibilityConverter : IValueConverter
{
    /// <summary>True: visible when the value is null (no selection). False: visible when a value exists.</summary>
    public bool ShowWhenNull { get; set; }

    public object Convert(object? value, Type targetType, object? parameter, CultureInfo culture)
    {
        var visible = ShowWhenNull ? value is null : value is not null;
        return visible ? System.Windows.Visibility.Visible : System.Windows.Visibility.Collapsed;
    }

    public object ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}
