using System.Text;

namespace GameDesk.Cyber.Setup;

/// <summary>
/// One log file per run, written line by line with AutoFlush so a crash still leaves the
/// last step on disk. Every line is also raised through <see cref="Line"/> for the progress
/// window, and echoed to stdout in silent mode so CI captures it.
/// </summary>
internal sealed class SetupLog : IDisposable
{
    private static readonly string[] PreferredDirectories =
    {
        Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
            "GameDesk",
            "Cyber",
            "Logs"),
        Path.Combine(Path.GetTempPath(), "GameDeskCyberSetupLogs")
    };

    private readonly object gate = new();
    private readonly StreamWriter? writer;
    private readonly bool echo;

    private SetupLog(string? filePath, bool echo)
    {
        FilePath = filePath;
        this.echo = echo;
        if (filePath is null)
        {
            return;
        }

        var stream = new FileStream(filePath, FileMode.Append, FileAccess.Write, FileShare.ReadWrite);
        writer = new StreamWriter(stream, new UTF8Encoding(false)) { AutoFlush = true };
    }

    public event Action<string>? Line;

    public string? FilePath { get; }

    public static SetupLog Create(bool echo)
    {
        foreach (var directory in PreferredDirectories)
        {
            try
            {
                Directory.CreateDirectory(directory);
                var candidate = Path.Combine(directory, $"setup-{DateTime.Now:yyyyMMdd-HHmmss}.log");
                using (File.Create(candidate))
                {
                }

                return new SetupLog(candidate, echo);
            }
            catch (Exception)
            {
                // Try the next directory; a log is useful but never worth failing the install for.
            }
        }

        return new SetupLog(null, echo);
    }

    public void Info(string message) => Write("INFO ", message);

    public void Warn(string message) => Write("WARN ", message);

    public void Error(string message) => Write("ERROR", message);

    public void Write(string level, string message)
    {
        var line = $"{DateTime.Now:HH:mm:ss.fff} {level} {message}";
        lock (gate)
        {
            try
            {
                writer?.WriteLine(line);
            }
            catch (Exception)
            {
                // Never let logging break the install.
            }
        }

        if (echo)
        {
            Console.WriteLine(line);
        }

        Line?.Invoke(line);
    }

    public void Dispose()
    {
        lock (gate)
        {
            writer?.Dispose();
        }
    }
}
