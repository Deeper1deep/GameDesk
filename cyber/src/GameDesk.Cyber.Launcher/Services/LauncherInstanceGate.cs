using System.Threading;

namespace GameDesk.Cyber.Launcher.Services;

public static class LauncherInstanceGate
{
    private static readonly string UiRunningEventName =
        $@"Local\GameDeskCyberLauncherRunning-{Environment.UserName}";
    private static readonly string StartMutexName =
        $@"Local\GameDeskCyberLauncherStart-{Environment.UserName}";
    private static readonly string ActivationEventName =
        $@"Local\GameDeskCyberLauncherActivate-{Environment.UserName}";

    public static EventWaitHandle? TryCreateUiRunningSignal(out bool createdNew)
    {
        var signal = new EventWaitHandle(true, EventResetMode.ManualReset, UiRunningEventName, out createdNew);
        if (createdNew)
            return signal;

        signal.Dispose();
        return null;
    }

    public static bool IsUiRunning()
    {
        try
        {
            using var signal = EventWaitHandle.OpenExisting(UiRunningEventName);
            return signal.WaitOne(0);
        }
        catch (WaitHandleCannotBeOpenedException)
        {
            return false;
        }
    }

    public static void EnsureUiStarted()
    {
        using var startMutex = new Mutex(false, StartMutexName);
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
