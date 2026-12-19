using System.Threading;

namespace GameDesk.Cyber.Launcher.Services;

public static class LauncherInstanceGate
{
    private static readonly string UiMutexName =
        $@"Local\GameDeskCyberLauncher-{Environment.UserName}";
    private static readonly string StartMutexName =
        $@"Local\GameDeskCyberLauncherStart-{Environment.UserName}";
    private static readonly string ActivationEventName =
        $@"Local\GameDeskCyberLauncherActivate-{Environment.UserName}";

    public static Mutex? TryAcquireUiMutex()
    {
        var mutex = new Mutex(initiallyOwned: true, UiMutexName, out var createdNew);
        if (createdNew)
            return mutex;

        mutex.Dispose();
        return null;
    }

    public static bool IsUiRunning()
    {
        using var mutex = new Mutex(initiallyOwned: false, UiMutexName);
        try
        {
            if (!mutex.WaitOne(0))
                return true;

            mutex.ReleaseMutex();
            return false;
        }
        catch (AbandonedMutexException)
        {
            mutex.ReleaseMutex();
            return false;
        }
    }

    public static void EnsureUiStarted()
    {
        using var startMutex = new Mutex(initiallyOwned: false, StartMutexName);
        var ownsStartMutex = false;
        try
        {
            try
            {
                ownsStartMutex = startMutex.WaitOne(0);
            }
            catch (AbandonedMutexException)
            {
                ownsStartMutex = true;
            }

            if (!ownsStartMutex || IsUiRunning())
                return;

            var executable = Environment.ProcessPath
                ?? throw new InvalidOperationException("The Launcher executable path is unavailable.");
            var start = new System.Diagnostics.ProcessStartInfo(executable)
            {
                UseShellExecute = true,
                WorkingDirectory = AppContext.BaseDirectory
            };
            start.ArgumentList.Add("--ui");
            System.Diagnostics.Process.Start(start);
        }
        finally
        {
            if (ownsStartMutex)
                startMutex.ReleaseMutex();
        }
    }

    public static EventWaitHandle CreateActivationSignal() =>
        new(false, EventResetMode.AutoReset, ActivationEventName);

    public static void SignalExistingInstance()
    {
        try
        {
            using var signal = EventWaitHandle.OpenExisting(ActivationEventName);
            signal.Set();
        }
        catch (WaitHandleCannotBeOpenedException)
        {
            // The existing instance may be shutting down; the watchdog will recreate it.
        }
    }

    public static bool ShouldRestoreForSession(bool sessionActive, bool gameRunning) =>
        sessionActive || gameRunning;

    public static bool KeepRunningWhenWindowCloses => true;
}
