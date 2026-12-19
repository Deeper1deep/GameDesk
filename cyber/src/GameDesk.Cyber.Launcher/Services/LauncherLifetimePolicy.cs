namespace GameDesk.Cyber.Launcher.Services;

public static class LauncherLifetimePolicy
{
    public static bool ShouldCancelWindowClose => true;

    public static bool ShouldShowWindow(bool sessionActive, bool gameRunning, bool wasGameRunning) =>
        !gameRunning && (sessionActive || wasGameRunning);
}
