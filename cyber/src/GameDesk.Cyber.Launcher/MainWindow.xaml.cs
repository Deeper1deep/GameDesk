using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Windows;
using GameDesk.Cyber.Domain.Launching;
using System.Windows.Media;
using System.Windows.Threading;
using GameDesk.Cyber.Launcher.Services;

namespace GameDesk.Cyber.Launcher;

public partial class MainWindow : Window
{
    private readonly LauncherPipeClient _pipeClient = new();
    private readonly ObservableCollection<LauncherGameOption> _games = [];
    private readonly DispatcherTimer _refreshTimer = new() { Interval = TimeSpan.FromSeconds(1) };
    private bool _gameRunning;
    private bool _refreshing;
    private bool _allowCloseForShutdown;

    public MainWindow()
    {
        InitializeComponent();
        AvailableGamesList.ItemsSource = _games;
        AvailableGamesList.SelectionChanged += (_, _) =>
            LaunchGameButton.IsEnabled = _games.Count > 0 && AvailableGamesList.SelectedItem is LauncherGameOption &&
                                         !_gameRunning;
        Loaded += MainWindow_Loaded;
        Closing += MainWindow_Closing;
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
        var gameWasRunning = _gameRunning;
        _gameRunning = state.GameRunning;
        if (_gameRunning)
        {
            if (IsVisible)
                Hide();
            return;
        }

        if (LauncherLifetimePolicy.ShouldShowWindow(state.SessionActive, _gameRunning, gameWasRunning) &&
            !IsVisible)
        {
            Show();
            Activate();
        }

        if (Application.Current is App app && app.ActivationSignal?.WaitOne(0) == true)
        {
            Show();
            Activate();
        }

        UpdateAvailableGames(state.AvailableGames);
        LaunchGameButton.IsEnabled = state.CanLaunchGames &&
                                     AvailableGamesList.SelectedItem is LauncherGameOption &&
                                     !_gameRunning;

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
        if (AvailableGamesList.SelectedItem is not LauncherGameOption game || _gameRunning)
            return;

        LaunchGameButton.IsEnabled = false;
        try
        {
            using var timeout = new CancellationTokenSource(CyberLaunchTimeout.Default);
            await _pipeClient.RequestGameLaunchAsync(game.GameId, timeout.Token);
            _gameRunning = true;
            Hide();
        }
        catch (Exception exception)
        {
            StatusTitleText.Text = "Could not launch game";
            StatusBodyText.Text = exception.Message;
            LaunchGameButton.IsEnabled = false;
        }
    }

    internal void AllowShutdownClose() => _allowCloseForShutdown = true;

    private void MainWindow_Closing(object? sender, CancelEventArgs e)
    {
        if (_allowCloseForShutdown || !LauncherLifetimePolicy.ShouldCancelWindowClose)
            return;

        // The full-screen UI is disposable; the Agent and watchdog own the session.
        // Keep this process alive and let it restore the window when the session is active.
        e.Cancel = true;
        Hide();
    }

    private static string FormatDuration(long milliseconds)
    {
        var duration = TimeSpan.FromMilliseconds(Math.Max(0, milliseconds));
        var totalHours = (long)duration.TotalHours;
        return $"{totalHours:00}:{duration.Minutes:00}:{duration.Seconds:00}";
    }
}