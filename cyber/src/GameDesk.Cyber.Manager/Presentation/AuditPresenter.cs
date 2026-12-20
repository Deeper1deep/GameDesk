using System.Globalization;
using System.Text.Json;

namespace GameDesk.Cyber.Manager.Presentation;

/// <summary>
/// Renders an audit entry the way a shop owner reads it: an Arabic action name, the name of the
/// thing that was touched, and a short summary instead of the raw JSON the Server stores.
/// </summary>
public static class AuditPresenter
{
    private static readonly Dictionary<string, string> Actions = new(StringComparer.OrdinalIgnoreCase)
    {
        ["checkout.paid"] = "تحصيل جلسة",
        ["invoice.refunded"] = "استرداد فاتورة",
        ["invoice.cancelled"] = "إلغاء فاتورة",
        ["shift.opened"] = "فتح وردية",
        ["shift.closed"] = "إغلاق وردية",
        ["expense.recorded"] = "تسجيل مصروف",
        ["user.created"] = "إضافة مستخدم",
        ["user.updated"] = "تعديل مستخدم",
        ["user.password-reset"] = "إعادة تعيين كلمة مرور",
        ["user.bootstrap-created"] = "إنشاء حساب المالك",
        ["device.session-cleanup-override"] = "حل تعثر تنظيف جهاز"
    };

    public static string ActionLabel(string action) =>
        Actions.TryGetValue(action, out var label) ? label : "عملية تانية";

    public static string Target(string targetType, string targetId, string? resolvedName) => targetType switch
    {
        "device" => resolvedName is null ? "جهاز" : $"جهاز {resolvedName}",
        "user" => resolvedName is null ? "مستخدم" : $"مستخدم {resolvedName}",
        "invoice" => $"فاتورة {targetId}",
        "session" => "جلسة",
        "shift" => "وردية",
        _ => resolvedName ?? string.Empty
    };

    public static string Details(string action, string detailsJson)
    {
        if (string.IsNullOrWhiteSpace(detailsJson))
            return string.Empty;

        try
        {
            using var document = JsonDocument.Parse(detailsJson);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
                return string.Empty;

            return action.ToLowerInvariant() switch
            {
                "checkout.paid" => Join(Invoice(root), Money(root, "AmountMinor"), Method(root)),
                "invoice.refunded" or "invoice.cancelled" => Join(Reason(root), Money(root, "AmountMinor")),
                "shift.opened" => Join(Prefixed("عهدة البداية", Money(root, "OpeningFloatMinor"))),
                "shift.closed" => Join(
                    Prefixed("المعدود", Money(root, "countedCashMinor")),
                    Prefixed("الفرق", Money(root, "cashDifferenceMinor"))),
                "expense.recorded" => Join(Money(root, "AmountMinor"), Method(root)),
                "user.created" => Join(Role(root), Enabled(root)),
                "user.updated" => Join(Role(root), Enabled(root)),
                "user.password-reset" => "اتغيرت كلمة المرور واتقفلت جلسات الدخول المفتوحة",
                "device.session-cleanup-override" => Join(Reason(root)),
                _ => string.Empty
            };
        }
        catch (JsonException)
        {
            return string.Empty;
        }
    }

    private static string? Prefixed(string label, string? value) =>
        string.IsNullOrWhiteSpace(value) ? null : $"{label} {value}";

    private static string? Invoice(JsonElement root) =>
        Text(root, "InvoiceNumber") is { } number ? $"فاتورة {number}" : null;

    private static string? Reason(JsonElement root) =>
        Text(root, "reason") is { } reason ? $"السبب: {reason}" : null;

    private static string? Method(JsonElement root) =>
        Text(root, "PaymentMethod") is { } method ? ArabicLabels.Translate(method) : null;

    private static string? Role(JsonElement root) =>
        Text(root, "role") is { } role ? $"الدور: {ArabicLabels.Translate(role)}" : null;

    private static string? Enabled(JsonElement root) =>
        TryGet(root, "isEnabled", out var value) && value.ValueKind is JsonValueKind.True or JsonValueKind.False
            ? (value.GetBoolean() ? "مفعّل" : "موقوف")
            : null;

    private static string? Money(JsonElement root, string name) =>
        TryGet(root, name, out var value) && value.ValueKind == JsonValueKind.Number && value.TryGetInt64(out var minor)
            ? (minor / 100m).ToString("N2", CultureInfo.InvariantCulture) + " ج.م"
            : null;

    private static string? Text(JsonElement root, string name) =>
        TryGet(root, name, out var value) && value.ValueKind == JsonValueKind.String &&
        !string.IsNullOrWhiteSpace(value.GetString())
            ? value.GetString()
            : null;

    private static bool TryGet(JsonElement root, string name, out JsonElement value)
    {
        foreach (var property in root.EnumerateObject())
        {
            if (string.Equals(property.Name, name, StringComparison.OrdinalIgnoreCase))
            {
                value = property.Value;
                return true;
            }
        }

        value = default;
        return false;
    }

    private static string Join(params string?[] parts) =>
        string.Join(" • ", parts.Where(part => !string.IsNullOrWhiteSpace(part)));
}
