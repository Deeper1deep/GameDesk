using System.ComponentModel;
using System.Diagnostics;
using GameDesk.Cyber.Launcher.Services;
using Xunit;

namespace GameDesk.Cyber.Launcher.Tests;

public sealed class TrackedGameProcessTests
{
    [Fact]
    public async Task TerminatingTheJobStopsTheGameAndItsChildProcesses()
    {
        var windowsDirectory = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
        var powershell = Path.Combine(
            windowsDirectory, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        var ping = Path.Combine(Environment.SystemDirectory, "ping.exe");
        var pidFile = Path.Combine(Path.GetTempPath(), $"gamedesk-cyber-child-{Guid.NewGuid():N}.txt");

        var command = $"Start-Sleep -Seconds 2; $child = Start-Process -FilePath '{ping}' -ArgumentList '-t 127.0.0.1' -PassThru; Set-Content -LiteralPath '{pidFile}' -Value $child.Id; Wait-Process -Id $child.Id";
        var startInfo = new ProcessStartInfo
        {
            FileName = powershell,
            UseShellExecute = false,
            CreateNoWindow = true
        };
        startInfo.ArgumentList.Add("-NoProfile");
        startInfo.ArgumentList.Add("-NonInteractive");
        startInfo.ArgumentList.Add("-Command");
        startInfo.ArgumentList.Add(command);

        try
        {
            using var tracked = TrackedGameProcess.Start(startInfo);
            var deadline = DateTimeOffset.UtcNow + TimeSpan.FromSeconds(15);
            while ((!File.Exists(pidFile) || new FileInfo(pidFile).Length == 0) &&
                   DateTimeOffset.UtcNow < deadline)
                await Task.Delay(100);

            Assert.True(File.Exists(pidFile) && new FileInfo(pidFile).Length > 0,
                "The child game process did not start.");
            var childPid = int.Parse((await File.ReadAllTextAsync(pidFile)).Trim());
            Assert.True(IsProcessRunning(childPid), "The child process should be running before the job is closed.");

            tracked.Terminate();

            await tracked.Process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(8));
            await WaitForProcessExitAsync(childPid, TimeSpan.FromSeconds(8));
            Assert.False(IsProcessRunning(childPid));
        }
        finally
        {
            try
            {
                File.Delete(pidFile);
            }
            catch (IOException)
            {
                // A temporary test marker must not mask the actual test result.
            }
        }
    }

    private static async Task WaitForProcessExitAsync(int processId, TimeSpan timeout)
    {
        var deadline = DateTimeOffset.UtcNow + timeout;
        while (DateTimeOffset.UtcNow < deadline)
        {
            if (!IsProcessRunning(processId))
                return;

            await Task.Delay(100);
        }

        throw new TimeoutException($"Child process {processId} did not exit after its Job Object closed.");
    }

    private static bool IsProcessRunning(int processId)
    {
        try
        {
            using var process = Process.GetProcessById(processId);
            return !process.HasExited;
        }
        catch (ArgumentException)
        {
            return false;
        }
        catch (InvalidOperationException)
        {
            return false;
        }
        catch (Win32Exception)
        {
            return false;
        }
    }
}
