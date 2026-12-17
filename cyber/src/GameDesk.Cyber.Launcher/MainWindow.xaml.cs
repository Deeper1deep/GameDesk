using System.Collections.ObjectModel;
using System.Diagnostics;
using System.IO;
using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Threading;
using GameDesk.Cyber.Launcher.Services;

namespace GameDesk.Cyber.Launcher;

public partial class MainWindow : Window
{
    private readonly LauncherPipeClient _pipeClient = new();
    private readonly ObservableCollection<LauncherGameOption> _games = [];
    private readonly DispatcherTimer _refreshTimer = new() { Interval = TimeSpan.FromSeconds(1) };
    private Process? _gameProcess;
    private string? _sessionDataDirectory;
    private bool _refreshing;

    public MainWindow()
    {
        InitializeComponent();
        AvailableGamesList.ItemsSource = _games;
        AvailableGamesList.SelectionChanged += (_, _) =>
            LaunchGameButton.IsEnabled = _games.Count > 0 && AvailableGamesList.SelectedItem is LauncherGameOption &&
                                         _gameProcess is null;
        Loaded += MainWindow_Loaded;
        Closed += (_, _) => _refreshTimer.Stop();
        _refreshTimer.Tick += RefreshTimer_Tick;
    }

    private async void MainWindow_Loaded(object sender, RoutedEventArgs e)
    {
        await RefreshStateAsync();
        _refreshTimer.Start();
    }

    private async void RefreshTimer_Tick(object? sender, EventArgs e)
    {
        if (_refreshing)
            return;

        await RefreshStateAsync();
    }

    private async Task RefreshStateAsync()
    {
        if (_refreshing)
            return;

        _refreshing = true;
        try
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(3));
            var state = await _pipeClient.GetStateAsync(timeout.Token);
            UpdateInterface(state);
        }
        catch (Exception)
        {
            UpdateInterface(new LauncherStateSnapshot(
                ServerConnected: false,
                SessionActive: false,
                CanLaunchGames: false,
                StatusMessage: "The local Agent is unavailable. Please wait for staff.",
                RemainingMilliseconds: null,
                UpdatedAtUtc: DateTimeOffset.UtcNow,
                AvailableGames: []));
        }
        finally
        {
            _refreshing = false;
        }
    }

    private void UpdateInterface(LauncherStateSnapshot state)
    {
        _sessionDataDirectory = state.SessionDataDirectory;
        LocalClockText.Text = DateTime.Now.ToString("HH:mm:ss");
        UpdateAvailableGames(state.AvailableGames);
        LaunchGameButton.IsEnabled = state.CanLaunchGames &&
                                     AvailableGamesList.SelectedItem is LauncherGameOption &&
                                     _gameProcess is null;

        if (!state.CanLaunchGames && _gameProcess is { HasExited: false })
            StopTrackedGame();

        ConnectionStatusText.Text = state.ServerConnected
            ? "Connected to GameDesk"
            : "Connection unavailable";
        ConnectionDot.Fill = state.ServerConnected
            ? Brushes.MediumSeaGreen
            : Brushes.DarkOrange;

        StatusBodyText.Text = state.StatusMessage;

        if (!state.ServerConnected)
        {
            StatusTitleText.Text = "Connection unavailable";
            StatusIconText.Text = "!";
            StatusIconBorder.Background = new SolidColorBrush(Color.FromRgb(88, 64, 30));
            RemainingTimePanel.Visibility = Visibility.Collapsed;
            GameLibraryPanel.Visibility = Visibility.Collapsed;
            return;
        }

        if (state.CanLaunchGames)
        {
            StatusTitleText.Text = "Your session is active";
            StatusIconText.Text = "✓";
            StatusIconBorder.Background = new SolidColorBrush(Color.FromRgb(27, 92, 76));
            GameLibraryPanel.Visibility = Visibility.Visible;

            if (state.RemainingMilliseconds is { } remaining)
            {
                RemainingTimePanel.Visibility = Visibility.Visible;
                RemainingTimeText.Text = FormatDuration(remaining);
                RemainingTimeText.Foreground = remaining <= 60_000
                    ? Brushes.Khaki
                    : Brushes.White;
            }
            else
            {
                RemainingTimePanel.Visibility = Visibility.Collapsed;
            }

            return;
        }

        RemainingTimePanel.Visibility = Visibility.Collapsed;
        GameLibraryPanel.Visibility = Visibility.Collapsed;
        StatusIconBorder.Background = new SolidColorBrush(Color.FromRgb(38, 50, 71));

        if (state.SessionActive)
        {
            StatusTitleText.Text = "Session paused";
            StatusIconText.Text = "Ⅱ";
        }
        else if (state.StatusMessage.Contains("ended", StringComparison.OrdinalIgnoreCase))
        {
            StatusTitleText.Text = "Session ended";
            StatusIconText.Text = "✓";
        }
        else
        {
            StatusTitleText.Text = "Welcome";
            StatusIconText.Text = "G";
        }
    }

    private void UpdateAvailableGames(IReadOnlyList<LauncherGameOption> latestGames)
    {
        var selectedId = (AvailableGamesList.SelectedItem as LauncherGameOption)?.GameId;
        var changed = _games.Count != latestGames.Count ||
                      !_games.Select(x => x.GameId).SequenceEqual(latestGames.Select(x => x.GameId));

        if (changed)
        {
            _games.Clear();
            foreach (var game in latestGames)
                _games.Add(game);

            if (selectedId is { } previous)
                AvailableGamesList.SelectedItem = _games.FirstOrDefault(x => x.GameId == previous);
            if (AvailableGamesList.SelectedItem is null && _games.Count > 0)
                AvailableGamesList.SelectedIndex = 0;
        }

        GameLibraryMessageText.Text = _games.Count == 0
            ? "No games are configured for this PC. Please ask the cashier."
            : $"{_games.Count} approved game(s) are available on this PC.";
    }

    private async void LaunchGameButton_Click(object sender, RoutedEventArgs e)
    {
        if (AvailableGamesList.SelectedItem is not LauncherGameOption game ||
            _gameProcess is { HasExited: false })
            return;

        LaunchGameButton.IsEnabled = false;
        try
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            var grant = await _pipeClient.RequestGameLaunchAsync(game.GameId, timeout.Token);

            if (grant.GameId != game.GameId ||
                !Path.IsPathFullyQualified(grant.ExecutablePath) ||
                !string.Equals(Path.GetExtension(grant.ExecutablePath), ".exe", StringComparison.OrdinalIgnoreCase) ||
                !File.Exists(grant.ExecutablePath) ||
                !Path.IsPathFullyQualified(grant.WorkingDirectory) ||
                !Directory.Exists(grant.WorkingDirectory))
                throw new InvalidOperationException("The approved game installation is not available on this PC.");

            var startInfo = new ProcessStartInfo
            {
                FileName = grant.ExecutablePath,
                WorkingDirectory = grant.WorkingDirectory,
                Arguments = grant.Arguments,
                UseShellExecute = false,
                CreateNoWindow = false
            };

            if (string.IsNullOrWhiteSpace(_sessionDataDirectory))
                throw new InvalidOperationException("The secure customer session workspace is not available; the game cannot be launched.");

            var sessionRoot = Path.GetFullPath(_sessionDataDirectory);
            var temporaryDirectory = Path.Combine(sessionRoot, "Temp");
            var cacheDirectory = Path.Combine(sessionRoot, "Cache");
            Directory.CreateDirectory(temporaryDirectory);
            Directory.CreateDirectory(cacheDirectory);

            // Keep application-owned data inside the per-session workspace where supported.
            // Do not override USERPROFILE or Windows known folders globally: doing so can
            // break Steam/DRM account state and other machine-level app integrations.
            startInfo.Environment["GAMEDESK_SESSION_DATA"] = sessionRoot;
            startInfo.Environment["TEMP"] = temporaryDirectory;
            startInfo.Environment["TMP"] = temporaryDirectory;
            startInfo.Environment["XDG_CACHE_HOME"] = cacheDirectory;

            var process = Process.Start(startInfo);

            if (process is null)
                throw new InvalidOperationException("Windows could not start the selected game.");

            _gameProcess = process;
            Hide();
            _ = ObserveGameProcessAsync(process);
        }
        catch (Exception exception)
        {
            StatusTitleText.Text = "Could not launch game";
            StatusBodyText.Text = exception.Message;
            LaunchGameButton.IsEnabled = true;
        }
    }

    private async Task ObserveGameProcessAsync(Process process)
    {
        try
        {
            await process.WaitForExitAsync();
        }
        catch (InvalidOperationException)
        {
            // The process may have exited between the launch and wait calls.
        }
        finally
        {
            if (ReferenceEquals(_gameProcess, process))
                _gameProcess = null;

            process.Dispose();
            await RefreshStateAsync();
            if (!IsVisible)
                Show();
            Activate();
        }
    }

    private void StopTrackedGame()
    {
        var process = _gameProcess;
        if (process is null)
            return;

        // Leave disposal to ObserveGameProcessAsync so it can finish waiting
        // for the process handle after Windows terminates the process tree.
        _gameProcess = null;
        try
        {
            if (!process.HasExited)
                process.Kill(entireProcessTree: true);
        }
        catch (Exception)
        {
            // The process may have already exited or been stopped by Windows.
        }

        if (!IsVisible)
            Show();
    }

    private static string FormatDuration(long milliseconds)
    {
        var duration = TimeSpan.FromMilliseconds(Math.Max(0, milliseconds));
        var totalHours = (long)duration.TotalHours;
        return $"{totalHours:00}:{duration.Minutes:00}:{duration.Seconds:00}";
    }
}