using System.Diagnostics;
using System.Security.Principal;
using Microsoft.Win32;

namespace GameDesk.Cyber.Agent.Probe;

internal static class Program
{
    [STAThread]
    private static int Main(string[] args)
    {
        string? probeRoot = null;
        try
        {
            if (args.Length != 2)
                throw new ArgumentException("The probe requires exactly a marker directory and a protected game-install directory.");

            probeRoot = Path.GetFullPath(args[0]);
            var gameInstall = Path.GetFullPath(args[1]);
            Directory.CreateDirectory(probeRoot);
            File.WriteAllText(Path.Combine(probeRoot, "started.txt"), "started");

            using var identity = WindowsIdentity.GetCurrent();
            var sid = identity.User?.Value
                ?? throw new InvalidOperationException("Windows did not expose the disposable customer's SID.");
            var principal = new WindowsPrincipal(identity);
            var profile = Path.GetFullPath(Environment.GetEnvironmentVariable("USERPROFILE")
                ?? throw new InvalidOperationException("USERPROFILE is missing from the disposable environment."));

            var markerDirectories = new[]
            {
                Path.Combine(RequiredEnvironmentVariable("APPDATA"), "GameDeskProbe"),
                Path.Combine(RequiredEnvironmentVariable("LOCALAPPDATA"), "GameDeskProbe"),
                Path.Combine(RequiredEnvironmentVariable("TEMP"), "GameDeskProbe"),
                RequiredEnvironmentVariable("GAMEDESK_SESSION_DATA")
            };

            foreach (var directory in markerDirectories)
            {
                Directory.CreateDirectory(directory);
                File.WriteAllText(Path.Combine(directory, "customer.marker"), sid);
            }

            using (var hiveKey = Registry.CurrentUser.CreateSubKey(
                       @"Software\GameDeskCyberDisposableSessionProbe", writable: true)
                   ?? throw new InvalidOperationException("The disposable HKCU registry hive could not be opened."))
            {
                hiveKey.SetValue("CustomerSid", sid, RegistryValueKind.String);
            }

            File.WriteAllText(Path.Combine(probeRoot, "account.txt"), Environment.UserName);
            File.WriteAllText(Path.Combine(probeRoot, "sid.txt"), sid);
            File.WriteAllText(Path.Combine(probeRoot, "profile.txt"), profile);
            File.WriteAllText(
                Path.Combine(probeRoot, "session-id.txt"),
                Process.GetCurrentProcess().SessionId.ToString(System.Globalization.CultureInfo.InvariantCulture));
            File.WriteAllText(
                Path.Combine(probeRoot, "is-admin.txt"),
                principal.IsInRole(WindowsBuiltInRole.Administrator).ToString());

            var canModifyGameInstall = true;
            try
            {
                File.WriteAllText(Path.Combine(gameInstall, "customer-write-test.txt"), sid);
            }
            catch (UnauthorizedAccessException)
            {
                canModifyGameInstall = false;
            }

            File.WriteAllText(
                Path.Combine(probeRoot, "can-modify-game-install.txt"),
                canModifyGameInstall.ToString());
            File.WriteAllText(Path.Combine(probeRoot, "complete.txt"), "complete");
            return 0;
        }
        catch (Exception exception)
        {
            try
            {
                if (!string.IsNullOrWhiteSpace(probeRoot))
                    File.WriteAllText(Path.Combine(probeRoot, "failure.txt"), exception.ToString());
            }
            catch
            {
                // The test harness will also report the process exit code if the
                // disposable account cannot write its diagnostic marker.
            }

            return 1;
        }
    }

    private static string RequiredEnvironmentVariable(string name) =>
        Environment.GetEnvironmentVariable(name)
        ?? throw new InvalidOperationException($"The disposable environment variable {name} is missing.");
}
