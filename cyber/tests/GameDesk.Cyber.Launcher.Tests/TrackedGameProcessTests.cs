using System.Diagnostics;
using GameDesk.Cyber.Launcher.Services;
using Xunit;

namespace GameDesk.Cyber.Launcher.Tests;

public sealed class TrackedGameProcessTests
{
    [Fact]
    public async Task TerminatingTheJobStopsTheGameAndItsChildProcesses()
    {
        var commandProcessor = Path.Combine(Environment.SystemDirectory, "cmd.exe");
        var initialPingIds = GetProcessIds("ping");

        // Keep cmd.exe alive long enough to join the job before it starts a
        // child ping.exe. The child then runs independently until the job closes.
        var startInfo = new ProcessStartInfo
        {
            FileName = commandProcessor,
            UseShellExecute = false,
            CreateNoWindow = true
        };
        startInfo.ArgumentList.Add("/c");
        startInfo.ArgumentList.Add(
            "ping 127.0.0.1 -n 4 > nul & start \"\" /b ping 127.0.0.1 -t");

        using var tracked = TrackedGameProcess.Start(startInfo);

        var childPid = await WaitForNewProcessAsync("ping", initialPingIds, TimeSpan.FromSeconds(12));
        Assert.NotEqual(0, childPid);

        tracked.Terminate();

        await tracked.Process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(8));
        await WaitForProcessExitAsync(childPid, TimeSpan.FromSeconds(8));
        Assert.False(IsProcessRunning(childPid));
    }

    private static HashSet<int> GetProcessIds(string processName)
    {
        var ids = new HashSet<int>();
        foreach (var process in Process.GetProcessesByName(processName))
        {
            using (process)
                ids.Add(process.Id);
        }

        return ids;
    }

    private static async Task<int> WaitForNewProcessAsync(
        string processName,
        IReadOnlySet<int> initialIds,
        TimeSpan timeout)
    {
        var deadline = DateTimeOffset.UtcNow + timeout;
        while (DateTimeOffset.UtcNow < deadline)
        {
            foreach (var process in Process.GetProcessesByName(processName))
            {
                using (process)
                {
                    if (!initialIds.Contains(process.Id))
                        return process.Id;
                }
            }

            await Task.Delay(100);
        }

        throw new TimeoutException($"A new {processName} child process was not observed.");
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
    }
}
