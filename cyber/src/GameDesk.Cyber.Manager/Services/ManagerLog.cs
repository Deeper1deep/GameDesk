using System.IO;
using System.Text;

namespace GameDesk.Cyber.Manager.Services;

/// <summary>
/// Local append-only failure log. Everything the operator should not have to read on screen
/// (HTTP status, server error codes, English exception text, stack traces) is written here instead.
/// Logging never throws: a failed write must not become a second failure.
/// </summary>
public static class ManagerLog
{
    private static readonly object Gate = new();

    public static string LogDirectory => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "GameDesk", "Cyber", "Logs");

    public static void Error(string category, Exception exception) =>
        Append(category, exception.ToString());

    public static void Error(string category, string message) => Append(category, message);

    private static void Append(string category, string text)
    {
        try
        {
            lock (Gate)
            {
                System.IO.Directory.CreateDirectory(LogDirectory);
                var path = Path.Combine(LogDirectory, $"manager-{DateTime.Now:yyyyMMdd}.log");
                var entry = new StringBuilder()
                    .Append(DateTimeOffset.Now.ToString("yyyy-MM-dd HH:mm:ss zzz"))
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
}
