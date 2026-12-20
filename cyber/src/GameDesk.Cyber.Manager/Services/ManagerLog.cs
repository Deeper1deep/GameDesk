using System.IO;
using System.Text;

namespace GameDesk.Cyber.Manager.Services;

/// <summary>
/// Local append-only failure log. Everything the operator should not have to read on screen
/// (HTTP status, server error codes, English exception text, stack traces) is written here instead.
/// Repeats of the same failure are throttled, because the dashboard retries every few seconds while
/// the Server is unreachable and that must not fill the disk. Logging never throws.
/// </summary>
public static class ManagerLog
{
    private static readonly object Gate = new();
    private static readonly TimeSpan RepeatWindow = TimeSpan.FromMinutes(5);
    private static string _lastSignature = string.Empty;
    private static DateTimeOffset _lastWrittenAt = DateTimeOffset.MinValue;

    public static string LogDirectory => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "GameDesk", "Cyber", "Logs");

    public static void Error(string category, Exception exception) =>
        Append(category, exception.ToString());

    public static void Error(string category, string message) => Append(category, message);

    private static void Append(string category, string text)
    {
        var signature = category + "|" + FirstLine(text);

        try
        {
            lock (Gate)
            {
                var now = DateTimeOffset.UtcNow;
                if (signature == _lastSignature && now - _lastWrittenAt < RepeatWindow)
                    return;

                _lastSignature = signature;
                _lastWrittenAt = now;

                System.IO.Directory.CreateDirectory(LogDirectory);
                var path = Path.Combine(LogDirectory, $"manager-{DateTime.Now:yyyyMMdd}.log");
                var entry = new StringBuilder()
                    .Append(now.ToLocalTime().ToString("yyyy-MM-dd HH:mm:ss zzz"))
                    .Append(" [").Append(category).Append("] ")
                    .AppendLine(text)
                    .AppendLine()
                    .ToString();
                File.AppendAllText(path, entry, Encoding.UTF8);
            }
        }
        catch
        {
            // A logging failure must never reach the operator.
        }
    }

    private static string FirstLine(string text)
    {
        var index = text.IndexOfAny(['\r', '\n']);
        return index < 0 ? text : text[..index];
    }
}
