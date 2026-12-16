using System.Collections.ObjectModel;
using System.Net.Http;
using System.Windows;
using GameDesk.Cyber.Manager.Services;

namespace GameDesk.Cyber.Manager;

public partial class MainWindow : Window
{
    private readonly ManagerSessionStore _sessionStore = new();
    private readonly ObservableCollection<DeviceRow> _devices = [];
    private CyberApiClient? _api;
    private PersistedManagerSession? _session;
    private bool _busy;

    public MainWindow()
    {
        InitializeComponent();
        DevicesGrid.ItemsSource = _devices;
        Loaded += MainWindow_Loaded;
    }

    private async void MainWindow_Loaded(object sender, RoutedEventArgs e)
    {
        var saved = _sessionStore.Load();
        if (saved is null || saved.ExpiresAtUtc <= DateTimeOffset.UtcNow)
        {
            _sessionStore.Clear();
            return;
        }

        try
        {
            _session = saved;
            _api = new CyberApiClient(saved.ServerUrl);
            _api.SetAccessToken(saved.AccessToken);
            var identity = await _api.GetIdentityAsync();
            SignedInText.Text = $"{identity.DisplayName} • {identity.Role}";
            await ShowDashboardAsync();
        }
        catch
        {
            _sessionStore.Clear();
            _api?.Dispose();
            _api = null;
            _session = null;
            ShowLogin();
        }
    }

    private void SetupLink_Click(object sender, RoutedEventArgs e)
    {
        SetupServerUrlBox.Text = ServerUrlBox.Text;
        SetupMessageText.Text = string.Empty;
        LoginView.Visibility = Visibility.Collapsed;
        DashboardView.Visibility = Visibility.Collapsed;
        SetupView.Visibility = Visibility.Visible;
    }

    private void SetupBackButton_Click(object sender, RoutedEventArgs e)
    {
        ServerUrlBox.Text = SetupServerUrlBox.Text;
        SetupView.Visibility = Visibility.Collapsed;
        ShowLogin();
    }

    private async void CreateOwnerButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        SetBusy(true);
        SetupMessageText.Text = string.Empty;

        try
        {
            using var setupApi = new CyberApiClient(SetupServerUrlBox.Text);
            await setupApi.BootstrapOwnerAsync(
                BootstrapSecretBox.Password,
                SetupUserNameBox.Text.Trim(),
                SetupDisplayNameBox.Text.Trim(),
                SetupPasswordBox.Password);

            ServerUrlBox.Text = SetupServerUrlBox.Text;
            UserNameBox.Text = SetupUserNameBox.Text.Trim();
            PasswordBox.Clear();
            BootstrapSecretBox.Clear();
            SetupPasswordBox.Clear();

            SetupView.Visibility = Visibility.Collapsed;
            ShowLogin();
            LoginErrorText.Text = "Owner account created. Sign in with the new credentials.";
            LoginErrorText.Foreground = System.Windows.Media.Brushes.LightGreen;
        }
        catch (Exception exception)
        {
            SetupMessageText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void LoginButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        SetBusy(true);
        LoginErrorText.Text = string.Empty;

        try
        {
            _api?.Dispose();
            _api = new CyberApiClient(ServerUrlBox.Text);
            var login = await _api.LoginAsync(UserNameBox.Text.Trim(), PasswordBox.Password);
            _session = new PersistedManagerSession(
                ServerUrlBox.Text.Trim(),
                login.AccessToken,
                login.ExpiresAtUtc,
                login.DisplayName,
                login.Role);
            _sessionStore.Save(_session);
            PasswordBox.Clear();
            SignedInText.Text = $"{login.DisplayName} • {login.Role}";
            await ShowDashboardAsync();
        }
        catch (Exception exception)
        {
            LoginErrorText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async Task ShowDashboardAsync()
    {
        if (_api is null) return;
        LoginView.Visibility = Visibility.Collapsed;
        DashboardView.Visibility = Visibility.Visible;
        ServerStatusText.Text = $"Connected • {_session?.ServerUrl}";
        await RefreshDevicesAsync();
    }

    private async void RefreshButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        SetBusy(true);
        try
        {
            await RefreshDevicesAsync();
            DashboardMessageText.Text = $"Updated {DateTime.Now:t}";
        }
        catch (Exception exception)
        {
            DashboardMessageText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async Task RefreshDevicesAsync()
    {
        if (_api is null) return;
        var devices = await _api.GetDevicesAsync();
        _devices.Clear();
        foreach (var device in devices)
            _devices.Add(new DeviceRow(device));

        TotalDevicesText.Text = devices.Count.ToString();
        OnlineDevicesText.Text = devices.Count(x => x.Status == "Online").ToString();
        BusyDevicesText.Text = devices.Count(x => x.Status == "Busy").ToString();
        OfflineDevicesText.Text = devices.Count(x => x.Status == "Offline").ToString();
    }

    private async void PairingButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        SetBusy(true);
        try
        {
            var invitation = await _api.CreatePairingInvitationAsync();
            PairingCodeText.Text = $"CODE  {invitation.Code}";
            DashboardMessageText.Text = $"Expires {invitation.ExpiresAtUtc.ToLocalTime():t}";
        }
        catch (Exception exception)
        {
            DashboardMessageText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void LogoutButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        SetBusy(true);
        try
        {
            if (_api is not null)
                await _api.LogoutAsync();
        }
        catch
        {
            // Clearing the local token is still required if the server is offline.
        }
        finally
        {
            _sessionStore.Clear();
            _session = null;
            _api?.Dispose();
            _api = null;
            _devices.Clear();
            PairingCodeText.Text = string.Empty;
            DashboardView.Visibility = Visibility.Collapsed;
            ShowLogin();
            SetBusy(false);
        }
    }

    private void ShowLogin()
    {
        LoginView.Visibility = Visibility.Visible;
        SetupView.Visibility = Visibility.Collapsed;
        DashboardView.Visibility = Visibility.Collapsed;
        LoginErrorText.Text = string.Empty;
        SignedInText.Text = string.Empty;
    }

    private void SetBusy(bool busy)
    {
        _busy = busy;
        LoginButton.IsEnabled = !busy;
        CreateOwnerButton.IsEnabled = !busy;
        LoginButton.Content = busy ? "Please wait…" : "Sign in";
        CreateOwnerButton.Content = busy ? "Please wait…" : "Create owner account";
    }

    private static string SafeMessage(Exception exception) =>
        exception is HttpRequestException
            ? "Cannot reach the server. Check the address and local network."
            : exception is TaskCanceledException
                ? "The server did not respond in time."
                : exception.Message;
}

public sealed class DeviceRow
{
    public DeviceRow(DeviceSummary device)
    {
        DisplayName = device.DisplayName;
        Status = device.Status;
        MachineName = device.MachineName;
        AgentVersion = device.AgentVersion;
        CpuText = device.CpuUsagePercent is { } cpu ? $"{cpu:0}%" : "—";
        MemoryText = device.MemoryUsedBytes is { } used && device.MemoryTotalBytes is { } total
            ? $"{used / 1_048_576:N0}/{total / 1_048_576:N0} MB"
            : "—";
        LastSeenText = device.LastSeenAtUtc?.ToLocalTime().ToString("g") ?? "Never";
    }

    public string DisplayName { get; }
    public string Status { get; }
    public string MachineName { get; }
    public string AgentVersion { get; }
    public string CpuText { get; }
    public string MemoryText { get; }
    public string LastSeenText { get; }
}