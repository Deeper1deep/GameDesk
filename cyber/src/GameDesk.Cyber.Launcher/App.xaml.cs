using System.Windows;
using System.Windows.Threading;
using GameDesk.Cyber.Launcher.Services;

namespace GameDesk.Cyber.Launcher;

public partial class App : Application
{
    private EventWaitHandle? _uiRunningSignal;
    private EventWaitHandle? _activationSignal;
    private DispatcherTimer? _watchdogTimer;

    internal EventWaitHandle? ActivationSignal => _activationSignal;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        if (e.Args.Any(x => string.Equals(x, "--watchdog", StringComparison.OrdinalIgnoreCase)))
        {
            ShutdownMode = ShutdownMode.OnExplicitShutdown;
            LauncherInstanceGate.EnsureUiStarted();
            _watchdogTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(2) };
            _watchdogTimer.Tick += (_, _) => LauncherInstanceGate.EnsureUiStarted();
            _watchdogTimer.Start();
            return;
        }

        _uiRunningSignal = LauncherInstanceGate.TryCreateUiRunningSignal(out var createdNew);
        if (!createdNew || _uiRunningSignal is null)
        {
            LauncherInstanceGate.SignalExistingInstance();
            Shutdown();
            return;
        }

        _activationSignal = LauncherInstanceGate.CreateActivationSignal();
        SessionEnding += (_, _) =>
        {
            if (this.MainWindow is GameDesk.Cyber.Launcher.MainWindow launcherWindow)
                launcherWindow.AllowShutdownClose();
        };
        ShutdownMode = ShutdownMode.OnMainWindowClose;
        var window = new MainWindow();
        MainWindow = window;
        window.Show();
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _watchdogTimer?.Stop();
        _activationSignal?.Dispose();
        _uiRunningSignal?.Dispose();
        base.OnExit(e);
    }
}
