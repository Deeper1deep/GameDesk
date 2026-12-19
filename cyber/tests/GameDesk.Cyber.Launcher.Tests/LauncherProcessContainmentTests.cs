using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using GameDesk.Cyber.Agent.Services;
using Xunit;

namespace GameDesk.Cyber.Launcher.Tests;

public sealed class LauncherProcessContainmentTests
{
    [Fact]
    public async Task ClosingLauncherJobTerminatesGameAndEveryDescendantProcess()
    {
        if (!OperatingSystem.IsWindows())
            return;

        var powershell = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.System),
            @"WindowsPowerShell\v1.0\powershell.exe");
        Assert.True(File.Exists(powershell), $"Windows PowerShell was not found at {powershell}.");

        var marker = Path.Combine(Path.GetTempPath(), $"gamedesk-job-child-{Guid.NewGuid():N}.txt");
        var startGate = Path.Combine(Path.GetTempPath(), $"gamedesk-job-start-{Guid.NewGuid():N}.gate");
        var childId = 0;
        using var game = StartPowerShell(powershell,
            $"while (-not (Test-Path '{startGate.Replace("'", "''")}')) {{ Start-Sleep -Milliseconds 50 }}; " +
            "$child = Start-Process -FilePath $PSHOME\\powershell.exe -ArgumentList @('-NoProfile','-NonInteractive','-Command','Start-Sleep -Seconds 600') -PassThru; " +
            $"[IO.File]::WriteAllText('{marker.Replace("'", "''")}', [string]$child.Id); Start-Sleep -Seconds 600");

        try
        {
            using var job = WindowsKillOnCloseJob.Create();
            job.Assign(game);
            await File.WriteAllTextAsync(startGate, "start");

            var deadline = DateTime.UtcNow.AddSeconds(15);
            while (!File.Exists(marker) && DateTime.UtcNow < deadline)
                await Task.Delay(100);

            Assert.True(File.Exists(marker), "The fake game did not start its child process.");
            childId = int.Parse(await File.ReadAllTextAsync(marker));
            using var child = Process.GetProcessById(childId);
            Assert.False(game.HasExited, "The fake game exited before the containment assertion.");
            Assert.False(child.HasExited, "The fake game's child process exited before containment was closed.");

            // Closing the exact Job Object owned by the Agent must terminate both
            // the primary game process and its spawned descendant.
            job.Dispose();

            await WaitForExitAsync(game, TimeSpan.FromSeconds(10));
            await WaitForExitAsync(child, TimeSpan.FromSeconds(10));
            Assert.True(game.HasExited, "Closing the launcher job left the game process running.");
            Assert.True(child.HasExited, "Closing the launcher job left a descendant game process running.");
        }
        finally
        {
            TryKill(game);
            if (childId > 0)
            {
                try
                {
                    using var child = Process.GetProcessById(childId);
                    TryKill(child);
                }
                catch (ArgumentException) { }
            }
            try { File.Delete(marker); } catch (IOException) { }
            try { File.Delete(startGate); } catch (IOException) { }
        }
    }

    private static Process StartPowerShell(string executable, string command)
    {
        var start = new ProcessStartInfo(executable)
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardError = true,
            RedirectStandardOutput = true
        };
        start.ArgumentList.Add("-NoProfile");
        start.ArgumentList.Add("-NonInteractive");
        start.ArgumentList.Add("-Command");
        start.ArgumentList.Add(command);
        return Process.Start(start) ?? throw new InvalidOperationException("Could not start the fake game process.");
    }

    private static async Task WaitForExitAsync(Process process, TimeSpan timeout)
    {
        using var cancellation = new CancellationTokenSource(timeout);
        try
        {
            await process.WaitForExitAsync(cancellation.Token);
        }
        catch (OperationCanceledException)
        {
            throw new Xunit.Sdk.XunitException($"Process {process.Id} survived Job Object closure.");
        }
    }

    private static void TryKill(Process process)
    {
        try
        {
            if (!process.HasExited)
                process.Kill(entireProcessTree: true);
        }
        catch (InvalidOperationException) { }
        catch (System.ComponentModel.Win32Exception) { }
    }
}
