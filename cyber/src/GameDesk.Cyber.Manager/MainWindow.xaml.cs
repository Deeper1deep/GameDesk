using System.Collections.ObjectModel;
using System.ComponentModel;
using System.IO;
using System.Globalization;
using Microsoft.Win32;
using System.Net.Http;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Media;
using System.Windows.Threading;
using GameDesk.Cyber.Manager.Services;
using GameDesk.Cyber.Domain.Sessions;

namespace GameDesk.Cyber.Manager;

public partial class MainWindow : Window
{
    private readonly ManagerSessionStore _sessionStore = new();
    private readonly ObservableCollection<DeviceRow> _devices = [];
    private readonly ObservableCollection<SessionRow> _sessions = [];
    private readonly ObservableCollection<SessionExpiryAlertRow> _sessionAlerts = [];
    private readonly SessionExpiryAlertTracker _expiryAlertTracker = new();
    private readonly ManagerPreferencesStore _preferencesStore = new();
    private readonly Dictionary<Guid, long> _alertedSessionSchedules = [];
    private int _expiryAlertLeadMinutes = 5;
    private readonly ObservableCollection<CyberCustomerSummary> _customers = [];
    private readonly ObservableCollection<CyberCustomerSessionHistory> _customerHistory = [];
    private readonly ObservableCollection<UnpaidSessionRow> _unpaidSessions = [];
    private readonly ObservableCollection<CyberManagedUser> _managedUsers = [];
    private readonly ObservableCollection<CyberAuditRow> _auditRows = [];
    private readonly ObservableCollection<InvoiceRow> _invoices = [];
    private readonly ObservableCollection<DevicePeriodReportRow> _devicePeriodRows = [];
    private CyberPeriodReport? _periodReport;
    private readonly ObservableCollection<GameRow> _games = [];
    private readonly ObservableCollection<CyberGameReleaseView> _gameReleases = [];
    private readonly ObservableCollection<CyberGameDeploymentView> _gameDeployments = [];
    private CyberApiClient? _api;
    private CyberInvoice? _lastInvoice;
    private PersistedManagerSession? _session;
    private readonly DispatcherTimer _refreshTimer = new() { Interval = TimeSpan.FromSeconds(5) };
    private bool _busy;
    private bool IsShopManager => _session?.Role is "Owner" or "Manager";

    public MainWindow()
    {
        InitializeComponent();
        var configuredLoopbackPort = Environment.GetEnvironmentVariable("GameDesk__Cyber__Network__Port");
        var defaultPort = int.TryParse(configuredLoopbackPort, out var parsedPort) && parsedPort is >= 1024 and <= 65535
            ? parsedPort
            : 5180;
        var defaultServerUrl = $"http://127.0.0.1:{defaultPort}";
        ServerUrlBox.Text = defaultServerUrl;
        SetupServerUrlBox.Text = defaultServerUrl;
        DevicesGrid.ItemsSource = _devices;
        SessionsGrid.ItemsSource = _sessions;
        SessionAlertsGrid.ItemsSource = _sessionAlerts;
        _expiryAlertLeadMinutes = _preferencesStore.LoadExpiryAlertLeadMinutes();
        ExpiryAlertLeadMinutesBox.Text = _expiryAlertLeadMinutes.ToString(CultureInfo.InvariantCulture);
        ExpiryAlertSettingStatusText.Text = $"Current: {_expiryAlertLeadMinutes} min";
        foreach (var alerted in _preferencesStore.LoadAlertedSessionSchedules())
        {
            _alertedSessionSchedules[alerted.Key] = alerted.Value;
            _expiryAlertTracker.RestoreAlertedSchedule(alerted.Key, alerted.Value);
        }
        CustomersGrid.ItemsSource = _customers;
        CustomerHistoryGrid.ItemsSource = _customerHistory;
        UnpaidSessionsGrid.ItemsSource = _unpaidSessions;
        ManagedUsersGrid.ItemsSource = _managedUsers;
        AuditEntriesGrid.ItemsSource = _auditRows;
        InvoicesGrid.ItemsSource = _invoices;
        DevicePeriodReportGrid.ItemsSource = _devicePeriodRows;
        PeriodFromDatePicker.SelectedDate = DateTime.Today;
        PeriodToDatePicker.SelectedDate = DateTime.Today;
        DailyReportDatePicker.SelectedDate = DateTime.Today;
        GameCatalogGrid.ItemsSource = _games;
        GameTargetDeviceBox.ItemsSource = _devices;
        GameReleasesListBox.ItemsSource = _gameReleases;
        GameDeploymentsListBox.ItemsSource = _gameDeployments;
        _refreshTimer.Tick += RefreshTimer_Tick;
        Closed += (_, _) => _refreshTimer.Stop();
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
        var managerAccess = IsShopManager;
        var ownerAccess = string.Equals(_session?.Role, "Owner", StringComparison.OrdinalIgnoreCase);
        foreach (var roleOption in ManagedUserRoleBox.Items.OfType<ComboBoxItem>())
        {
            var roleName = roleOption.Content?.ToString();
            roleOption.Visibility = ownerAccess || string.Equals(roleName, "Cashier", StringComparison.OrdinalIgnoreCase)
                ? Visibility.Visible
                : Visibility.Collapsed;
        }
        DevicesTab.Visibility = managerAccess ? Visibility.Visible : Visibility.Collapsed;
        GameLibraryTab.Visibility = managerAccess ? Visibility.Visible : Visibility.Collapsed;
        SessionsPricingTab.Visibility = managerAccess ? Visibility.Visible : Visibility.Collapsed;
        CustomersTab.Visibility = Visibility.Visible;
        UsersTab.Visibility = managerAccess ? Visibility.Visible : Visibility.Collapsed;
        AuditTab.Visibility = managerAccess ? Visibility.Visible : Visibility.Collapsed;
        SessionAlertsTab.Visibility = Visibility.Visible;
        InvoicesTab.Visibility = managerAccess ? Visibility.Visible : Visibility.Collapsed;
        ReportsTab.Visibility = managerAccess ? Visibility.Visible : Visibility.Collapsed;
        CashierTab.Visibility = Visibility.Visible;
        DailyReportBorder.Visibility = managerAccess ? Visibility.Visible : Visibility.Collapsed;
        if (!managerAccess)
            CashierTab.IsSelected = true;
        ServerStatusText.Text = $"Connected • {_session?.ServerUrl}";
        await RefreshDashboardAsync();
        _refreshTimer.Start();
    }

    private async void RefreshTimer_Tick(object? sender, EventArgs e)
    {
        if (_busy || _api is null || DashboardView.Visibility != Visibility.Visible)
            return;

        SetBusy(true);
        try
        {
            if (IsShopManager)
            {
                await RefreshDevicesAsync();
                await RefreshSessionsAsync();
                await RefreshCustomersAsync();
                await RefreshCashierAsync();
                await RefreshManagedUsersAsync();
                await RefreshAuditAsync();
                await RefreshInvoicesAsync();
                await RefreshGamesAsync();
            }
            else
            {
                await RefreshSessionsAsync();
                await RefreshCashierAsync();
            }
            ServerStatusText.Text = $"Connected • {_session?.ServerUrl}";
        }
        catch (Exception exception)
        {
            ServerStatusText.Text = "Server connection interrupted";
            DashboardMessageText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void RefreshButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        SetBusy(true);
        try
        {
            await RefreshDashboardAsync();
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

    private async Task RefreshDashboardAsync()
    {
        if (!IsShopManager)
        {
            await RefreshSessionsAsync();
            await RefreshCashierAsync();
            return;
        }

        await RefreshDevicesAsync();
        await RefreshSessionsAsync();
        await RefreshCustomersAsync();
        await RefreshPricingAsync();
        await RefreshCashierAsync();
        await RefreshManagedUsersAsync();
        await RefreshAuditAsync();
        await RefreshInvoicesAsync();
        await RefreshGamesAsync();
        await RefreshGameDepotAsync();
    }

    private async Task RefreshDevicesAsync()
    {
        if (_api is null) return;
        var selectedDeviceId = (GameTargetDeviceBox.SelectedItem as DeviceRow)?.Id;
        var selectedGridDeviceId = (DevicesGrid.SelectedItem as DeviceRow)?.Id;
        var devices = await _api.GetDevicesAsync();
        _devices.Clear();
        foreach (var device in devices)
            _devices.Add(new DeviceRow(device));

        GameTargetDeviceBox.SelectedItem = selectedDeviceId is { } previousDevice
            ? _devices.FirstOrDefault(x => x.Id == previousDevice)
            : _devices.FirstOrDefault();

        if (GameTargetDeviceBox.SelectedItem is null && _devices.Count > 0)
            GameTargetDeviceBox.SelectedIndex = 0;

        TotalDevicesText.Text = devices.Count.ToString(CultureInfo.CurrentCulture);
        OnlineDevicesText.Text = devices.Count(x => x.Status == "Online" && !x.SessionCleanupPending).ToString(CultureInfo.CurrentCulture);
        BusyDevicesText.Text = devices.Count(x => x.Status == "Busy").ToString(CultureInfo.CurrentCulture);
        OfflineDevicesText.Text = devices.Count(x => x.Status == "Offline").ToString(CultureInfo.CurrentCulture);
        DevicesGrid.SelectedItem = selectedGridDeviceId is { } selected
            ? _devices.FirstOrDefault(x => x.Id == selected)
            : null;
        UpdateCleanupOverrideButton();
    }

    private void DevicesGrid_SelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e) =>
        UpdateCleanupOverrideButton();

    private void UpdateCleanupOverrideButton()
    {
        OverrideSessionCleanupButton.IsEnabled =
            DevicesGrid.SelectedItem is DeviceRow selected &&
            selected.SessionCleanupPending &&
            selected.SessionCleanupStalledAtUtc is not null;
    }

    private async void OverrideSessionCleanupButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (DevicesGrid.SelectedItem is not DeviceRow device ||
            !device.SessionCleanupPending ||
            device.SessionCleanupStalledAtUtc is null)
        {
            DashboardMessageText.Text = "Select a device with stalled cleanup first.";
            return;
        }

        var reasonBox = new TextBox
        {
            MinWidth = 380,
            MinHeight = 90,
            MaxLength = 500,
            AcceptsReturn = true,
            TextWrapping = TextWrapping.Wrap,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto
        };
        var verifiedBox = new CheckBox
        {
            Content = new TextBlock
            {
                Text = "I manually verified that the temporary Windows customer profile has been deleted from this PC.",
                TextWrapping = TextWrapping.Wrap,
                MaxWidth = 460
            },
            Margin = new Thickness(0, 10, 0, 10)
        };
        var confirmButton = new Button
        {
            Content = "Confirm profile deletion and restore device",
            IsDefault = true,
            IsEnabled = false,
            Padding = new Thickness(12, 7, 12, 7),
            Background = new SolidColorBrush(Color.FromRgb(143, 48, 56))
        };
        var cancelButton = new Button
        {
            Content = "Cancel",
            IsCancel = true,
            Padding = new Thickness(12, 7, 12, 7),
            Margin = new Thickness(8, 0, 0, 0)
        };
        var dialog = new Window
        {
            Title = $"Resolve cleanup • {device.DisplayName}",
            Owner = this,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            SizeToContent = SizeToContent.WidthAndHeight,
            ResizeMode = ResizeMode.NoResize,
            Content = new StackPanel
            {
                Margin = new Thickness(18),
                Children =
                {
                    new TextBlock
                    {
                        Text = "The Agent could not confirm deletion of the customer's temporary profile.",
                        TextWrapping = TextWrapping.Wrap,
                        FontWeight = FontWeights.Bold,
                        Margin = new Thickness(0, 0, 0, 7)
                    },
                    new TextBlock
                    {
                        Text = $"Last error: {device.CleanupError ?? "No error details were reported."}",
                        TextWrapping = TextWrapping.Wrap,
                        MaxWidth = 480,
                        Margin = new Thickness(0, 0, 0, 12)
                    },
                    new TextBlock
                    {
                        Text = "Do not continue until you have physically checked the PC and manually deleted the temporary profile if it still exists.",
                        TextWrapping = TextWrapping.Wrap,
                        MaxWidth = 480,
                        Foreground = Brushes.DarkRed,
                        Margin = new Thickness(0, 0, 0, 8)
                    },
                    new TextBlock { Text = "Reason (10–500 characters):", Margin = new Thickness(0, 0, 0, 4) },
                    reasonBox,
                    verifiedBox,
                    new StackPanel
                    {
                        Orientation = Orientation.Horizontal,
                        HorizontalAlignment = HorizontalAlignment.Right,
                        Children = { confirmButton, cancelButton }
                    }
                }
            }
        };
        void ValidateOverride()
        {
            confirmButton.IsEnabled =
                verifiedBox.IsChecked == true &&
                reasonBox.Text.Trim().Length is >= 10 and <= 500;
        }
        reasonBox.TextChanged += (_, _) => ValidateOverride();
        verifiedBox.Checked += (_, _) => ValidateOverride();
        verifiedBox.Unchecked += (_, _) => ValidateOverride();
        confirmButton.Click += (_, _) => dialog.DialogResult = true;

        if (dialog.ShowDialog() != true)
            return;

        var reason = reasonBox.Text.Trim();
        SetBusy(true);
        try
        {
            await _api.OverrideSessionCleanupAsync(device.Id, reason, true);
            await RefreshDevicesAsync();
            await RefreshAuditAsync();
            DashboardMessageText.Text =
                $"{device.DisplayName} restored after manual profile-deletion verification. The override was recorded in the audit log.";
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

    private async Task RefreshCustomersAsync()
    {
        if (_api is null) return;
        var selectedId = (CustomersGrid.SelectedItem as CyberCustomerSummary)?.CustomerId;
        var customers = await _api.GetCustomersAsync();
        _customers.Clear();
        foreach (var customer in customers)
            _customers.Add(customer);
        CustomersGrid.SelectedItem = selectedId is { } id
            ? _customers.FirstOrDefault(x => x.CustomerId == id)
            : null;
        CustomerListStatusText.Text = $"{_customers.Count:N0} saved customer(s)";
        if (CustomersGrid.SelectedItem is null)
        {
            _customerHistory.Clear();
            CustomerHistoryTitleText.Text = "Select a customer to view their history";
        }
    }

    private async void CustomersGrid_SelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
    {
        if (_api is null || CustomersGrid.SelectedItem is not CyberCustomerSummary customer)
            return;
        try
        {
            var history = await _api.GetCustomerHistoryAsync(customer.CustomerId);
            _customerHistory.Clear();
            foreach (var session in history.Sessions)
                _customerHistory.Add(session);
            CustomerHistoryTitleText.Text =
                $"{history.Name} • {history.PhoneNumber ?? "No phone"} • {history.Sessions.Count:N0} session(s)";
        }
        catch (Exception exception)
        {
            CustomerHistoryTitleText.Text = SafeMessage(exception);
        }
    }

    private async Task RefreshSessionsAsync()
    {
        if (_api is null) return;
        var sessions = await _api.GetOpenSessionsAsync();
        var activeIds = sessions.Select(x => x.SessionId).ToHashSet();
        foreach (var session in sessions)
        {
            // The server exposes the remaining time for both fixed-duration sessions
            // and open-ended sessions that later receive a purchased time extension.
            var scheduleBase = session.PlannedDurationMilliseconds;
            if (scheduleBase is null && session.RemainingMilliseconds is { } finiteRemaining)
            {
                scheduleBase = Math.Max(0, checked(
                    session.ActiveMilliseconds + finiteRemaining - session.ExtraPurchasedMilliseconds));
            }

            var decision = _expiryAlertTracker.Evaluate(
                session.SessionId,
                _expiryAlertLeadMinutes > 0 && string.Equals(session.Status, "Running", StringComparison.OrdinalIgnoreCase),
                scheduleBase,
                session.ExtraPurchasedMilliseconds,
                session.RemainingMilliseconds,
                checked((long)_expiryAlertLeadMinutes * 60_000));

            var existing = _sessionAlerts.FirstOrDefault(x => x.SessionId == session.SessionId);
            var currentSchedule = scheduleBase is { } planned
                ? checked(planned + session.ExtraPurchasedMilliseconds)
                : (long?)null;
            if (decision.ScheduleChanged)
            {
                if (existing is not null)
                    _sessionAlerts.Remove(existing);
                existing = null;
                _alertedSessionSchedules.Remove(session.SessionId);
                _preferencesStore.RemoveAlertedSessionSchedule(session.SessionId);
            }

            if (decision.ShouldAlert && currentSchedule is { } newSchedule)
            {
                _alertedSessionSchedules[session.SessionId] = newSchedule;
                _preferencesStore.SaveAlertedSessionSchedule(session.SessionId, newSchedule);
                _sessionAlerts.Add(new SessionExpiryAlertRow(session, DateTimeOffset.Now));
            }
            else if (existing is not null)
            {
                existing.UpdateRemaining(session.RemainingMilliseconds);
            }
            else if (currentSchedule is { } savedSchedule &&
                     _alertedSessionSchedules.TryGetValue(session.SessionId, out var alertedSchedule) &&
                     alertedSchedule == savedSchedule)
            {
                _sessionAlerts.Add(new SessionExpiryAlertRow(session, DateTimeOffset.Now, "Previously alerted"));
            }
        }

        var removed = _expiryAlertTracker.RetainOnly(activeIds);
        _preferencesStore.RetainAlertedSessions(activeIds);
        foreach (var sessionId in _alertedSessionSchedules.Keys.Where(id => !activeIds.Contains(id)).ToArray())
            _alertedSessionSchedules.Remove(sessionId);
        foreach (var sessionId in removed)
        {
            var alert = _sessionAlerts.FirstOrDefault(x => x.SessionId == sessionId);
            if (alert is not null)
                _sessionAlerts.Remove(alert);
        }

        _sessions.Clear();
        foreach (var session in sessions)
            _sessions.Add(new SessionRow(session));

        SessionAlertsEmptyText.Visibility = _sessionAlerts.Count == 0
            ? Visibility.Visible
            : Visibility.Collapsed;
        var alertByDevice = _sessionAlerts.ToDictionary(x => x.DeviceId);
        foreach (var device in _devices)
            device.SetExpiryAlert(alertByDevice.TryGetValue(device.Id, out var alert) ? alert : null);
    }

    private async Task RefreshCashierAsync()
    {
        if (_api is null) return;

        var shift = await _api.GetCurrentShiftAsync();
        CashierShiftStatusText.Text = shift.IsOpen
            ? $"OPEN • {shift.OpenedAtUtc?.ToLocalTime():g}"
            : "NO OPEN SHIFT";
        CashierShiftSummaryText.Text = shift.IsOpen
            ? $"Opened by {shift.OpenedBy}. Expected drawer: {FromMinorUnits(shift.ExpectedCashMinor)} EGP " +
              $"(cash sales {FromMinorUnits(shift.CashPaymentsMinor)} − cash expenses {FromMinorUnits(shift.CashExpensesMinor)} + float {FromMinorUnits(shift.OpeningFloatMinor)})."
            : "Open a shift before receiving payments or recording expenses.";
        OpenShiftButton.IsEnabled = !shift.IsOpen;
        CloseShiftButton.IsEnabled = shift.IsOpen;
        CheckoutButton.IsEnabled = shift.IsOpen;

        var selectedSessionId = (UnpaidSessionsGrid.SelectedItem as UnpaidSessionRow)?.SessionId;
        var completed = await _api.GetCompletedSessionsAsync();
        _unpaidSessions.Clear();
        foreach (var session in completed.Where(x => !x.IsPaid))
            _unpaidSessions.Add(new UnpaidSessionRow(session));

        UnpaidSessionsGrid.SelectedItem = selectedSessionId is { } selected
            ? _unpaidSessions.FirstOrDefault(x => x.SessionId == selected)
            : null;
        if (UnpaidSessionsGrid.SelectedItem is null && _unpaidSessions.Count > 0)
            UnpaidSessionsGrid.SelectedIndex = 0;

        if (_unpaidSessions.Count == 0)
            CheckoutSelectionText.Text = "No completed unpaid sessions.";
    }

    private async Task RefreshInvoicesAsync()
    {
        if (_api is null || !IsShopManager) return;
        var selectedId = (InvoicesGrid.SelectedItem as InvoiceRow)?.PaymentId;
        var invoices = await _api.GetInvoicesAsync();
        _invoices.Clear();
        foreach (var invoice in invoices)
            _invoices.Add(new InvoiceRow(invoice));
        InvoicesGrid.SelectedItem = selectedId is { } id
            ? _invoices.FirstOrDefault(x => x.PaymentId == id)
            : null;
        UpdateInvoiceActions();
    }

    private void UpdateInvoiceActions()
    {
        var selected = InvoicesGrid.SelectedItem as InvoiceRow;
        var actionable = selected?.Status == "Paid";
        RefundInvoiceButton.IsEnabled = actionable && !_busy;
        CancelInvoiceButton.IsEnabled = actionable && !_busy;
        InvoiceSelectionText.Text = selected is null
            ? "Select a paid invoice."
            : $"{selected.InvoiceNumber} • {selected.DeviceName} • {selected.AmountText} EGP • {selected.Status}";
    }

    private void InvoicesGrid_SelectionChanged(object sender, SelectionChangedEventArgs e) =>
        UpdateInvoiceActions();

    private async void RefreshInvoicesButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        SetBusy(true);
        try { await RefreshInvoicesAsync(); }
        catch (Exception exception) { InvoiceAdjustmentStatusText.Text = SafeMessage(exception); }
        finally { SetBusy(false); UpdateInvoiceActions(); }
    }

    private async void RefundInvoiceButton_Click(object sender, RoutedEventArgs e) =>
        await AdjustSelectedInvoiceAsync(refund: true);

    private async void CancelInvoiceButton_Click(object sender, RoutedEventArgs e) =>
        await AdjustSelectedInvoiceAsync(refund: false);

    private async Task AdjustSelectedInvoiceAsync(bool refund)
    {
        if (_busy || _api is null) return;
        if (InvoicesGrid.SelectedItem is not InvoiceRow selected || selected.Status != "Paid")
        {
            InvoiceAdjustmentStatusText.Text = "Select a paid invoice first.";
            return;
        }

        var reason = InvoiceAdjustmentReasonBox.Text.Trim();
        if (reason.Length is < 3 or > 500)
        {
            InvoiceAdjustmentStatusText.Text = "Enter a reason between 3 and 500 characters.";
            return;
        }

        var action = refund ? "refund" : "cancel";
        if (MessageBox.Show(
                $"Are you sure you want to {action} invoice {selected.InvoiceNumber} for {selected.AmountText} EGP?\nReason: {reason}",
                refund ? "Confirm invoice refund" : "Confirm invoice cancellation",
                MessageBoxButton.YesNo, MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var result = refund
                ? await _api.RefundInvoiceAsync(selected.InvoiceNumber, reason)
                : await _api.CancelInvoiceAsync(selected.InvoiceNumber, reason);
            InvoiceAdjustmentReasonBox.Clear();
            InvoiceAdjustmentStatusText.Text = refund
                ? $"Invoice refunded. {result.InvoiceNumber} • {FromMinorUnits(result.AmountMinor)} EGP."
                : $"Invoice cancelled. {result.InvoiceNumber}.";
            await RefreshInvoicesAsync();
            await RefreshAuditAsync();
            await RefreshCashierAsync();
        }
        catch (Exception exception)
        {
            InvoiceAdjustmentStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
            UpdateInvoiceActions();
        }
    }

    private async Task RefreshGamesAsync()
    {
        if (_api is null) return;
        var selectedGameId = (GameCatalogGrid.SelectedItem as GameRow)?.GameId;
        var games = await _api.GetGamesAsync();
        _games.Clear();
        foreach (var game in games)
            _games.Add(new GameRow(game));

        GameCatalogGrid.SelectedItem = selectedGameId is { } previousGame
            ? _games.FirstOrDefault(x => x.GameId == previousGame)
            : null;
    }

    private async void GameCatalogGrid_SelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
    {
        if (_busy)
            return;

        if (GameCatalogGrid.SelectedItem is not GameRow game)
        {
            SaveGameButton.Content = "Create game";
            return;
        }

        GameNameBox.Text = game.Name;
        GameCategoryBox.Text = game.Category;
        GameDescriptionBox.Text = game.Description;
        GameSortOrderBox.Text = game.SortOrder.ToString(CultureInfo.InvariantCulture);
        GameEnabledCheckBox.IsChecked = game.IsEnabled;
        SaveGameButton.Content = "Save changes";
        await LoadSelectedGameInstallationAsync();
        await RefreshGameDepotAsync();
    }

    private async void GameTargetDeviceBox_SelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
    {
        if (_busy)
            return;

        if (IsLoaded)
            await LoadSelectedGameInstallationAsync();
    }

    private async Task LoadSelectedGameInstallationAsync()
    {
        if (_api is null ||
            GameCatalogGrid.SelectedItem is not GameRow game ||
            GameTargetDeviceBox.SelectedItem is not DeviceRow device)
            return;

        try
        {
            var installations = await _api.GetDeviceGameInstallationsAsync(device.Id);
            var installation = installations.FirstOrDefault(x => x.GameId == game.GameId);
            GameExecutablePathBox.Text = installation?.ExecutablePath ?? string.Empty;
            GameWorkingDirectoryBox.Text = installation?.WorkingDirectory ?? string.Empty;
            GameArgumentsBox.Text = installation?.Arguments ?? string.Empty;
            GameInstallationEnabledCheckBox.IsChecked = installation?.IsEnabled ?? true;
            GameCustomerDataIsolationVerifiedCheckBox.IsChecked =
                installation?.CustomerDataIsolationVerified ?? false;
            GameCustomerDataReviewNotesBox.Text = installation?.CustomerDataReviewNotes ?? string.Empty;
            GameCustomerDataReviewStatusText.Text =
                installation?.CustomerDataIsolationVerified == true &&
                installation.CustomerDataReviewedAtUtc is { } reviewedAt
                    ? $"Verified on {reviewedAt.LocalDateTime:yyyy-MM-dd HH:mm} (this PC)"
                    : "Blocked: review this game's saves and caches on this PC before customer launch.";
        }
        catch (Exception exception)
        {
            GameEditorMessageText.Text = SafeMessage(exception);
        }
    }

    private void GameLaunchConfig_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!IsLoaded)
            return;

        GameCustomerDataIsolationVerifiedCheckBox.IsChecked = false;
        GameCustomerDataReviewNotesBox.Clear();
        GameCustomerDataReviewStatusText.Text =
            "Launch settings changed. Save them, inspect the game's data paths again, then approve a fresh review.";
    }

    private async void SaveGameButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (!int.TryParse(GameSortOrderBox.Text, NumberStyles.Integer, CultureInfo.InvariantCulture, out var sortOrder) ||
            sortOrder < 0)
        {
            GameEditorMessageText.Text = "Sort order must be a non-negative whole number.";
            return;
        }

        SetBusy(true);
        try
        {
            var selected = GameCatalogGrid.SelectedItem as GameRow;
            if (selected is null)
            {
                await _api.CreateGameAsync(
                    GameNameBox.Text.Trim(),
                    GameDescriptionBox.Text.Trim(),
                    GameCategoryBox.Text.Trim(),
                    sortOrder,
                    GameEnabledCheckBox.IsChecked == true);
                GameEditorMessageText.Text = "Game created.";
            }
            else
            {
                await _api.UpdateGameAsync(
                    selected.GameId,
                    GameNameBox.Text.Trim(),
                    GameDescriptionBox.Text.Trim(),
                    GameCategoryBox.Text.Trim(),
                    sortOrder,
                    GameEnabledCheckBox.IsChecked == true);
                GameEditorMessageText.Text = "Game details saved.";
            }

            await RefreshGamesAsync();
        }
        catch (Exception exception)
        {
            GameEditorMessageText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async Task RefreshGameDepotAsync()
    {
        if (_api is null || GameCatalogGrid.SelectedItem is not GameRow game)
        {
            _gameReleases.Clear();
            _gameDeployments.Clear();
            GameDepotStatusText.Text = "Select a game to manage releases.";
            return;
        }

        try
        {
            var releases = await _api.GetGameReleasesAsync(game.GameId);
            var deployments = await _api.GetGameDeploymentsAsync(game.GameId);
            _gameReleases.Clear();
            foreach (var release in releases.OrderByDescending(x => x.CreatedAtUtc))
                _gameReleases.Add(release);

            _gameDeployments.Clear();
            foreach (var deployment in deployments.OrderByDescending(x => x.UpdatedAtUtc).Take(50))
                _gameDeployments.Add(deployment);

            GameDepotStatusText.Text = _gameReleases.Count == 0
                ? "No published releases yet. Upload a ZIP package once, then distribute it to all configured PCs."
                : $"{_gameReleases.Count} published release(s) • {_gameDeployments.Count(x => x.Status == "Completed")} completed deployment(s) • {_gameDeployments.Count(x => x.Status is "Queued" or "Downloading")} pending.";
        }
        catch (Exception exception)
        {
            GameDepotStatusText.Text = SafeMessage(exception);
        }
    }

    private void BrowseGamePackageButton_Click(object sender, RoutedEventArgs e)
    {
        var dialog = new OpenFileDialog
        {
            Title = "Select game update package",
            Filter = "ZIP game packages (*.zip)|*.zip",
            CheckFileExists = true,
            Multiselect = false
        };

        if (dialog.ShowDialog(this) == true)
            GameReleasePackagePathBox.Text = dialog.FileName;
    }

    private async void UploadGameReleaseButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null)
            return;

        if (GameCatalogGrid.SelectedItem is not GameRow game)
        {
            GameDepotStatusText.Text = "Select a game before uploading a release.";
            return;
        }

        var version = GameReleaseVersionBox.Text.Trim();
        if (string.IsNullOrWhiteSpace(version))
        {
            GameDepotStatusText.Text = "Enter a version such as 1.2.0.";
            return;
        }

        var packagePath = GameReleasePackagePathBox.Text.Trim();
        if (!File.Exists(packagePath))
        {
            GameDepotStatusText.Text = "Choose an existing ZIP package.";
            return;
        }

        var channel = (GameReleaseChannelBox.SelectedItem as System.Windows.Controls.ComboBoxItem)?.Content?.ToString()
            ?? "stable";

        SetBusy(true);
        GameDepotStatusText.Text = "Uploading the release to the central server...";
        try
        {
            var release = await _api.UploadGameReleaseAsync(game.GameId, version, channel, packagePath);
            GameDepotStatusText.Text = $"Version {release.Version} uploaded and verified. Queueing all configured PCs...";
            var deployments = await _api.DeployGameReleaseAsync(game.GameId, release.ReleaseId);
            await RefreshGameDepotAsync();
            GameDepotStatusText.Text = $"Version {release.Version} published. Distribution queued for {deployments.Count} PC(s). The Agent installs it when each PC is idle.";
        }
        catch (Exception exception)
        {
            GameDepotStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void DeploySelectedGameReleaseButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null)
            return;

        if (GameCatalogGrid.SelectedItem is not GameRow game ||
            GameReleasesListBox.SelectedItem is not CyberGameReleaseView release)
        {
            GameDepotStatusText.Text = "Select a game and one of its published releases.";
            return;
        }

        SetBusy(true);
        try
        {
            var deployments = await _api.DeployGameReleaseAsync(game.GameId, release.ReleaseId);
            await RefreshGameDepotAsync();
            GameDepotStatusText.Text = $"Version {release.Version} queued for {deployments.Count} configured PC(s).";
        }
        catch (Exception exception)
        {
            GameDepotStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void SaveGameInstallationButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (GameCatalogGrid.SelectedItem is not GameRow game)
        {
            GameEditorMessageText.Text = "Select a game before configuring its installation.";
            return;
        }
        if (GameTargetDeviceBox.SelectedItem is not DeviceRow device)
        {
            GameEditorMessageText.Text = "Select a target PC.";
            return;
        }

        SetBusy(true);
        try
        {
            await _api.SaveGameInstallationAsync(
                device.Id,
                game.GameId,
                GameExecutablePathBox.Text.Trim(),
                string.IsNullOrWhiteSpace(GameWorkingDirectoryBox.Text)
                    ? null
                    : GameWorkingDirectoryBox.Text.Trim(),
                GameArgumentsBox.Text,
                GameInstallationEnabledCheckBox.IsChecked == true,
                GameCustomerDataIsolationVerifiedCheckBox.IsChecked == true,
                GameCustomerDataReviewNotesBox.Text);

            await RefreshGamesAsync();
            await LoadSelectedGameInstallationAsync();
            GameEditorMessageText.Text =
                GameCustomerDataIsolationVerifiedCheckBox.IsChecked == true
                    ? $"Installation saved for {device.DisplayName}; its customer-data review is active."
                    : $"Installation saved for {device.DisplayName}. Customer launches remain blocked until this PC's privacy review is completed.";
        }
        catch (Exception exception)
        {
            GameEditorMessageText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async Task RefreshPricingAsync()
    {
        if (_api is null) return;
        var pricing = await _api.GetPricingAsync();
        HourlyRateBox.Text = FromMinorUnits(pricing.HourlyRateMinor);
        MinimumChargeBox.Text = FromMinorUnits(pricing.MinimumChargeMinor);
        RoundingMinutesBox.Text = Math.Max(1, pricing.RoundingBucketMilliseconds / 60_000)
            .ToString(CultureInfo.InvariantCulture);

        PricingStatusText.Text = pricing.IsConfigured
            ? "Pricing is configured. Sessions can be started."
            : "Set an hourly rate greater than zero before starting sessions.";
        PricingStatusText.Foreground = pricing.IsConfigured
            ? (System.Windows.Media.Brush)FindResource("SecondaryBrush")
            : System.Windows.Media.Brushes.OrangeRed;
    }

    private void SaveExpiryAlertSettingButton_Click(object sender, RoutedEventArgs e)
    {
        if (!int.TryParse(ExpiryAlertLeadMinutesBox.Text, NumberStyles.None,
                CultureInfo.InvariantCulture, out var minutes) || minutes is < 0 or > 60)
        {
            ExpiryAlertSettingStatusText.Text = "Enter a whole number from 0 to 60. Zero disables warnings.";
            return;
        }

        try
        {
            _preferencesStore.SaveExpiryAlertLeadMinutes(minutes);
            _expiryAlertLeadMinutes = minutes;
            ExpiryAlertSettingStatusText.Text = minutes == 0
                ? "Warnings disabled"
                : $"Saved • {minutes} min before session end";
            DashboardMessageText.Text = "Session expiry alert setting saved.";
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            ExpiryAlertSettingStatusText.Text = "Could not save this setting on the current PC.";
        }
    }

    private async void SavePricingButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        SetBusy(true);
        try
        {
            if (!decimal.TryParse(HourlyRateBox.Text, NumberStyles.Number, CultureInfo.CurrentCulture, out var hourlyRate) ||
                hourlyRate <= 0)
                throw new InvalidOperationException("Enter a valid hourly rate greater than zero.");

            if (!decimal.TryParse(MinimumChargeBox.Text, NumberStyles.Number, CultureInfo.CurrentCulture, out var minimumCharge) ||
                minimumCharge < 0)
                throw new InvalidOperationException("Enter a valid non-negative minimum charge.");

            if (!int.TryParse(RoundingMinutesBox.Text, NumberStyles.Integer, CultureInfo.CurrentCulture, out var roundingMinutes) ||
                roundingMinutes is < 1 or > 60)
                throw new InvalidOperationException("Rounding must be between 1 and 60 minutes.");

            await _api.UpdatePricingAsync(
                ToMinorUnits(hourlyRate),
                ToMinorUnits(minimumCharge),
                checked(roundingMinutes * 60_000L),
                "Nearest");

            await RefreshPricingAsync();
            DashboardMessageText.Text = "Pricing saved successfully.";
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

    private async void OpenShiftButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (!decimal.TryParse(OpeningFloatBox.Text, NumberStyles.Number, CultureInfo.CurrentCulture, out var openingFloat) ||
            openingFloat < 0)
        {
            ExpenseStatusText.Text = "Enter a valid opening float.";
            return;
        }

        SetBusy(true);
        try
        {
            await _api.OpenShiftAsync(ToMinorUnits(openingFloat));
            await RefreshCashierAsync();
            DashboardMessageText.Text = "Cashier shift opened.";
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

    private async void CloseShiftButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (!decimal.TryParse(CountedCashBox.Text, NumberStyles.Number, CultureInfo.CurrentCulture, out var countedCash) ||
            countedCash < 0)
        {
            DashboardMessageText.Text = "Enter the actual cash counted in the drawer.";
            return;
        }

        if (MessageBox.Show(
                "Close the current shift using the cash amount you counted? This cannot be undone.",
                "Close cashier shift",
                MessageBoxButton.YesNo,
                MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var closed = await _api.CloseShiftAsync(ToMinorUnits(countedCash));
            var difference = closed.CashDifferenceMinor.GetValueOrDefault();
            DashboardMessageText.Text =
                $"Shift closed. Drawer difference: {FromMinorUnits(difference)} EGP.";
            await RefreshCashierAsync();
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

    private void UnpaidSessionsGrid_SelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
    {
        if (UnpaidSessionsGrid.SelectedItem is not UnpaidSessionRow selected)
            return;

        CheckoutSelectionText.Text =
            $"{selected.DeviceName} • {selected.ActiveText} played • {selected.AmountText} EGP due.";
        ReceivedAmountBox.Text = selected.AmountValue.ToString("0.00", CultureInfo.CurrentCulture);
    }

    private async void CheckoutButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (UnpaidSessionsGrid.SelectedItem is not UnpaidSessionRow selected)
        {
            ReceiptStatusText.Text = "Select a completed unpaid session first.";
            return;
        }

        if (!decimal.TryParse(ReceivedAmountBox.Text, NumberStyles.Number, CultureInfo.CurrentCulture, out var received) ||
            received < 0)
        {
            ReceiptStatusText.Text = "Enter a valid received amount.";
            return;
        }

        var method = (PaymentMethodBox.SelectedItem as System.Windows.Controls.ComboBoxItem)?.Content?.ToString() ?? "Cash";
        if (MessageBox.Show(
                $"Collect {FromMinorUnits(selected.AmountMinor)} EGP for {selected.DeviceName} by {method}?",
                "Confirm checkout",
                MessageBoxButton.YesNo,
                MessageBoxImage.Question) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var invoice = await _api.CheckoutSessionAsync(
                selected.SessionId, method, ToMinorUnits(received), Guid.NewGuid());
            _lastInvoice = invoice;
            InvoiceNumberBox.Text = invoice.InvoiceNumber;
            PrintInvoiceButton.IsEnabled = true;
            ReceiptStatusText.Text =
                $"Invoice {invoice.InvoiceNumber}\nPaid: {FromMinorUnits(invoice.AmountMinor)} EGP • " +
                $"Received: {FromMinorUnits(invoice.ReceivedMinor)} EGP • Change: {FromMinorUnits(invoice.ChangeMinor)} EGP";
            await RefreshCashierAsync();
        }
        catch (Exception exception)
        {
            ReceiptStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void LoadInvoiceButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;

        var invoiceNumber = InvoiceNumberBox.Text.Trim();
        if (string.IsNullOrWhiteSpace(invoiceNumber))
        {
            ReceiptStatusText.Text = "Enter an invoice number to retrieve it.";
            return;
        }

        SetBusy(true);
        try
        {
            _lastInvoice = await _api.GetInvoiceAsync(invoiceNumber);
            PrintInvoiceButton.IsEnabled = true;
            ReceiptStatusText.Text =
                $"Invoice {_lastInvoice.InvoiceNumber}\nPaid: {FromMinorUnits(_lastInvoice.AmountMinor)} EGP • " +
                $"Method: {_lastInvoice.PaymentMethod} • Cashier: {_lastInvoice.CashierDisplayName}";
        }
        catch (Exception exception)
        {
            _lastInvoice = null;
            PrintInvoiceButton.IsEnabled = false;
            ReceiptStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private void PrintInvoiceButton_Click(object sender, RoutedEventArgs e)
    {
        if (_lastInvoice is null)
        {
            ReceiptStatusText.Text = "Load or create an invoice before printing.";
            return;
        }

        var invoice = _lastInvoice;
        var dialog = new PrintDialog();
        if (dialog.ShowDialog() != true)
            return;

        var duration = TimeSpan.FromMilliseconds(Math.Max(0, invoice.ActiveMilliseconds));
        var durationText = $"{(long)duration.TotalHours:00}:{duration.Minutes:00}:{duration.Seconds:00}";
        var document = new FlowDocument
        {
            PagePadding = new Thickness(28),
            ColumnWidth = double.PositiveInfinity,
            FontFamily = new FontFamily("Consolas"),
            FontSize = 12
        };

        document.Blocks.Add(new Paragraph(new Run("GAMEDESK CYBER"))
        {
            TextAlignment = TextAlignment.Center,
            FontSize = 18,
            FontWeight = FontWeights.Bold,
            Margin = new Thickness(0, 0, 0, 4)
        });
        document.Blocks.Add(new Paragraph(new Run("SESSION PAYMENT RECEIPT"))
        {
            TextAlignment = TextAlignment.Center,
            FontSize = 11,
            Margin = new Thickness(0, 0, 0, 16)
        });
        document.Blocks.Add(new Paragraph(new Run($"Invoice: {invoice.InvoiceNumber}")));
        document.Blocks.Add(new Paragraph(new Run($"Date: {invoice.PaidAtUtc.ToLocalTime():g}")));
        document.Blocks.Add(new Paragraph(new Run($"Device: {invoice.DeviceName}")));
        document.Blocks.Add(new Paragraph(new Run($"Session: {invoice.SessionStartedAtUtc.ToLocalTime():g} - {invoice.SessionEndedAtUtc.ToLocalTime():g}")));
        document.Blocks.Add(new Paragraph(new Run($"Play time: {durationText}")));
        document.Blocks.Add(new Paragraph(new Run($"Payment: {invoice.PaymentMethod}")));
        document.Blocks.Add(new Paragraph(new Run($"Amount: {FromMinorUnits(invoice.AmountMinor):N2} EGP"))
        {
            FontSize = 15,
            FontWeight = FontWeights.Bold,
            Margin = new Thickness(0, 12, 0, 4)
        });
        document.Blocks.Add(new Paragraph(new Run($"Received: {FromMinorUnits(invoice.ReceivedMinor):N2} EGP")));
        document.Blocks.Add(new Paragraph(new Run($"Change: {FromMinorUnits(invoice.ChangeMinor):N2} EGP")));
        document.Blocks.Add(new Paragraph(new Run($"Cashier: {invoice.CashierDisplayName}")));
        document.Blocks.Add(new Paragraph(new Run("Thank you."))
        {
            TextAlignment = TextAlignment.Center,
            Margin = new Thickness(0, 18, 0, 0)
        });

        var paginator = ((IDocumentPaginatorSource)document).DocumentPaginator;
        paginator.PageSize = new Size(dialog.PrintableAreaWidth, dialog.PrintableAreaHeight);
        dialog.PrintDocument(paginator, $"GameDesk Invoice {invoice.InvoiceNumber}");
    }

    private async void AddExpenseButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (!decimal.TryParse(ExpenseAmountBox.Text, NumberStyles.Number, CultureInfo.CurrentCulture, out var amount) ||
            amount <= 0)
        {
            ExpenseStatusText.Text = "Enter an expense amount greater than zero.";
            return;
        }

        var description = ExpenseDescriptionBox.Text.Trim();
        var method = (ExpenseMethodBox.SelectedItem as System.Windows.Controls.ComboBoxItem)?.Content?.ToString() ?? "Cash";
        SetBusy(true);
        try
        {
            var expense = await _api.AddExpenseAsync(description, method, ToMinorUnits(amount));
            ExpenseStatusText.Text = $"Recorded {expense.Description}: {FromMinorUnits(expense.AmountMinor)} EGP.";
            ExpenseDescriptionBox.Clear();
            ExpenseAmountBox.Text = "0";
            await RefreshCashierAsync();
        }
        catch (Exception exception)
        {
            ExpenseStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void LoadPeriodReportButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (PeriodFromDatePicker.SelectedDate is not { } fromDate ||
            PeriodToDatePicker.SelectedDate is not { } toDate ||
            toDate.Date < fromDate.Date)
        {
            PeriodReportSummaryText.Text = "Choose a valid date range (from date must not be after to date).";
            return;
        }

        SetBusy(true);
        try
        {
            var report = await _api.GetPeriodReportAsync(
                DateOnly.FromDateTime(fromDate), DateOnly.FromDateTime(toDate));
            _periodReport = report;
            _devicePeriodRows.Clear();
            foreach (var device in report.Devices)
                _devicePeriodRows.Add(new DevicePeriodReportRow(device));

            PeriodReportSummaryText.Text =
                $"{report.FromDate:dd/MM/yyyy} – {report.ToDate:dd/MM/yyyy}  •  " +
                $"Revenue: {FromMinorUnits(report.TotalRevenueMinor):N2} EGP  •  " +
                $"Refunds: {FromMinorUnits(report.TotalRefundsMinor):N2} EGP  •  " +
                $"Net: {FromMinorUnits(report.NetRevenueMinor):N2} EGP  •  " +
                $"Sessions: {report.SessionsCount:N0}";
        }
        catch (Exception exception)
        {
            _periodReport = null;
            _devicePeriodRows.Clear();
            PeriodReportSummaryText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private void ExportPeriodSummaryButton_Click(object sender, RoutedEventArgs e)
    {
        if (_periodReport is not { } report)
        {
            PeriodReportSummaryText.Text = "Load a period report before exporting.";
            return;
        }

        var dialog = new SaveFileDialog
        {
            Title = "Export period summary",
            Filter = "CSV files (*.csv)|*.csv",
            FileName = $"cyber-report-{report.FromDate:yyyyMMdd}-{report.ToDate:yyyyMMdd}.csv",
            DefaultExt = ".csv",
            AddExtension = true
        };
        if (dialog.ShowDialog(this) != true) return;

        var csv = string.Join(Environment.NewLine, new[]
        {
            "FromDate,ToDate,TotalRevenueEGP,RefundsEGP,NetRevenueEGP,Sessions",
            string.Join(",", CsvField(report.FromDate.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture)),
                CsvField(report.ToDate.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture)),
                CsvField((report.TotalRevenueMinor / 100m).ToString("0.00", CultureInfo.InvariantCulture)),
                CsvField((report.TotalRefundsMinor / 100m).ToString("0.00", CultureInfo.InvariantCulture)),
                CsvField((report.NetRevenueMinor / 100m).ToString("0.00", CultureInfo.InvariantCulture)),
                report.SessionsCount.ToString(CultureInfo.InvariantCulture))
        });
        try
        {
            File.WriteAllText(dialog.FileName, csv + Environment.NewLine, new System.Text.UTF8Encoding(true));
            PeriodReportSummaryText.Text = $"Summary exported to {dialog.FileName}";
        }
        catch (Exception exception)
        {
            PeriodReportSummaryText.Text = SafeMessage(exception);
        }
    }

    private void ExportDeviceReportButton_Click(object sender, RoutedEventArgs e)
    {
        if (_periodReport is not { } report)
        {
            PeriodReportSummaryText.Text = "Load a period report before exporting.";
            return;
        }

        var dialog = new SaveFileDialog
        {
            Title = "Export device report",
            Filter = "CSV files (*.csv)|*.csv",
            FileName = $"cyber-devices-{report.FromDate:yyyyMMdd}-{report.ToDate:yyyyMMdd}.csv",
            DefaultExt = ".csv",
            AddExtension = true
        };
        if (dialog.ShowDialog(this) != true) return;

        var rows = new List<string> { "Device,NetRevenueEGP,Sessions,ActiveHours" };
        rows.AddRange(report.Devices.Select(device => string.Join(",",
            CsvField(device.DeviceName),
            CsvField((device.RevenueMinor / 100m).ToString("0.00", CultureInfo.InvariantCulture)),
            device.SessionsCount.ToString(CultureInfo.InvariantCulture),
            device.ActiveHours.ToString("0.00", CultureInfo.InvariantCulture))));
        try
        {
            File.WriteAllText(dialog.FileName, string.Join(Environment.NewLine, rows) + Environment.NewLine,
                new System.Text.UTF8Encoding(true));
            PeriodReportSummaryText.Text = $"Device report exported to {dialog.FileName}";
        }
        catch (Exception exception)
        {
            PeriodReportSummaryText.Text = SafeMessage(exception);
        }
    }

    private static string CsvField(string value)
    {
        var trimmed = value.TrimStart();
        var safe = trimmed.Length > 0 && (trimmed[0] == '=' || trimmed[0] == '+' ||
            trimmed[0] == '-' || trimmed[0] == '@')
            ? "'" + value
            : value;
        return "\"" + safe.Replace("\"", "\"\"", StringComparison.Ordinal) + "\"";
    }

    private async void LoadDailyReportButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (DailyReportDatePicker.SelectedDate is not { } selectedDate)
        {
            DailyReportText.Text = "Choose a report date.";
            return;
        }

        SetBusy(true);
        try
        {
            var report = await _api.GetDailyReportAsync(DateOnly.FromDateTime(selectedDate));
            DailyReportText.Text =
                $"Sales: {FromMinorUnits(report.TotalSalesMinor)} EGP " +
                $"(Cash {FromMinorUnits(report.CashSalesMinor)}, Card {FromMinorUnits(report.CardSalesMinor)}, " +
                $"Wallet {FromMinorUnits(report.WalletSalesMinor)}, Transfer {FromMinorUnits(report.TransferSalesMinor)}) • " +
                $"Refunds: {FromMinorUnits(report.TotalRefundsMinor)} EGP • Cancelled: {FromMinorUnits(report.TotalCancelledMinor)} EGP • " +
                $"Expenses: {FromMinorUnits(report.TotalExpensesMinor)} EGP • " +
                $"Net: {FromMinorUnits(report.NetRevenueMinor)} EGP • " +
                $"Paid sessions: {report.PaidSessionsCount:N0}.";
        }
        catch (Exception exception)
        {
            DailyReportText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async Task RefreshManagedUsersAsync()
    {
        if (_api is null) return;

        var selectedId = (ManagedUsersGrid.SelectedItem as CyberManagedUser)?.Id;
        var users = await _api.GetManagedUsersAsync();
        _managedUsers.Clear();
        foreach (var user in users)
            _managedUsers.Add(user);

        ManagedUsersGrid.SelectedItem = selectedId is { } id
            ? _managedUsers.FirstOrDefault(x => x.Id == id)
            : null;
    }

    private async Task RefreshAuditAsync()
    {
        if (_api is null) return;

        var entries = await _api.GetAuditEntriesAsync(100);
        _auditRows.Clear();
        foreach (var entry in entries)
            _auditRows.Add(new CyberAuditRow(entry));
    }

    private void ManagedUsersGrid_SelectionChanged(
        object sender,
        System.Windows.Controls.SelectionChangedEventArgs e)
    {
        if (ManagedUsersGrid.SelectedItem is not CyberManagedUser user)
            return;

        ManagedUserNameBox.Text = user.UserName;
        ManagedUserNameBox.IsEnabled = false;
        ManagedUserDisplayNameBox.Text = user.DisplayName;
        ManagedUserRoleBox.SelectedItem = ManagedUserRoleBox.Items
            .OfType<ComboBoxItem>()
            .FirstOrDefault(item => string.Equals(
                item.Content?.ToString(), user.Role, StringComparison.OrdinalIgnoreCase));
        ManagedUserEnabledBox.IsChecked = user.IsEnabled;
        ManagedUserPasswordBox.Clear();
        ManagedUserStatusText.Text = $"Editing {user.DisplayName} ({user.Role}).";
    }

    private void NewManagedUserButton_Click(object sender, RoutedEventArgs e)
    {
        ManagedUsersGrid.SelectedItem = null;
        ManagedUserNameBox.IsEnabled = true;
        ManagedUserNameBox.Clear();
        ManagedUserDisplayNameBox.Clear();
        ManagedUserRoleBox.SelectedIndex = 0;
        ManagedUserEnabledBox.IsChecked = true;
        ManagedUserPasswordBox.Clear();
        ManagedUserStatusText.Text = "Enter the new account details.";
    }

    private string SelectedManagedRole() =>
        (ManagedUserRoleBox.SelectedItem as ComboBoxItem)?.Content?.ToString() ?? "Cashier";

    private async void CreateManagedUserButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;

        var userName = ManagedUserNameBox.Text.Trim();
        var displayName = ManagedUserDisplayNameBox.Text.Trim();
        var password = ManagedUserPasswordBox.Password;
        var role = SelectedManagedRole();
        if (userName.Length is < 3 or > 40 ||
            displayName.Length is < 2 or > 120 ||
            password.Length is < 12 or > 256)
        {
            ManagedUserStatusText.Text =
                "Enter a username (3–40 characters), display name (2–120), and password (at least 12 characters).";
            return;
        }

        if (MessageBox.Show(
                $"Create {role} account '{userName}'?",
                "Create shop user",
                MessageBoxButton.YesNo,
                MessageBoxImage.Question) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var created = await _api.CreateManagedUserAsync(userName, displayName, password, role);
            ManagedUserPasswordBox.Clear();
            ManagedUserStatusText.Text = $"Created {created.DisplayName} ({created.Role}).";
            await RefreshManagedUsersAsync();
            await RefreshAuditAsync();
            ManagedUsersGrid.SelectedItem = _managedUsers.FirstOrDefault(x => x.Id == created.Id);
        }
        catch (Exception exception)
        {
            ManagedUserPasswordBox.Clear();
            ManagedUserStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void SaveManagedUserButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (ManagedUsersGrid.SelectedItem is not CyberManagedUser selected)
        {
            ManagedUserStatusText.Text = "Select an existing account first.";
            return;
        }

        var displayName = ManagedUserDisplayNameBox.Text.Trim();
        if (displayName.Length is < 2 or > 120)
        {
            ManagedUserStatusText.Text = "Display name must contain 2–120 characters.";
            return;
        }

        var role = SelectedManagedRole();
        var enabled = ManagedUserEnabledBox.IsChecked == true;
        if (MessageBox.Show(
                $"Save changes to '{selected.UserName}'? Existing sign-ins are revoked when the role or enabled state changes.",
                "Update shop user",
                MessageBoxButton.YesNo,
                MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var saved = await _api.UpdateManagedUserAsync(
                selected.Id, displayName, role, enabled);
            ManagedUserStatusText.Text = $"Saved {saved.DisplayName}.";
            await RefreshManagedUsersAsync();
            await RefreshAuditAsync();
            ManagedUsersGrid.SelectedItem = _managedUsers.FirstOrDefault(x => x.Id == saved.Id);
        }
        catch (Exception exception)
        {
            ManagedUserStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void ResetManagedUserPasswordButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (ManagedUsersGrid.SelectedItem is not CyberManagedUser selected)
        {
            ManagedUserStatusText.Text = "Select an account before resetting its password.";
            return;
        }

        var newPassword = ManagedUserPasswordBox.Password;
        if (newPassword.Length is < 12 or > 256)
        {
            ManagedUserStatusText.Text = "Password must contain at least 12 characters.";
            return;
        }

        if (MessageBox.Show(
                $"Reset the password for '{selected.UserName}'? All of that user's existing sign-ins will be revoked.",
                "Reset shop user password",
                MessageBoxButton.YesNo,
                MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            await _api.ResetManagedUserPasswordAsync(selected.Id, newPassword);
            ManagedUserPasswordBox.Clear();
            ManagedUserStatusText.Text = $"Password reset for {selected.UserName}.";
            await RefreshAuditAsync();
        }
        catch (Exception exception)
        {
            ManagedUserPasswordBox.Clear();
            ManagedUserStatusText.Text = SafeMessage(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void StartSessionButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (DevicesGrid.SelectedItem is not DeviceRow device)
        {
            DashboardMessageText.Text = "Select a PC before starting a session.";
            return;
        }

        if (!string.Equals(device.Status, "Online", StringComparison.Ordinal))
        {
            DashboardMessageText.Text = "The selected PC must be online and available.";
            return;
        }

        if (!int.TryParse(NewSessionMinutesBox.Text, NumberStyles.Integer, CultureInfo.CurrentCulture, out var minutes) ||
            minutes is < 0 or > 1_440)
        {
            DashboardMessageText.Text = "Enter a session duration from 0 to 1440 minutes. Use 0 for an open session.";
            return;
        }

        SetBusy(true);
        try
        {
            long? duration = minutes == 0 ? null : checked(minutes * 60_000L);
            var customer = string.IsNullOrWhiteSpace(NewSessionCustomerBox.Text)
                ? null
                : NewSessionCustomerBox.Text.Trim();
            var customerPhone = string.IsNullOrWhiteSpace(NewSessionCustomerPhoneBox.Text)
                ? null
                : NewSessionCustomerPhoneBox.Text.Trim();

            await _api.StartSessionAsync(device.Id, customer, customerPhone, duration);
            NewSessionCustomerBox.Clear();
            NewSessionCustomerPhoneBox.Clear();
            await RefreshCustomersAsync();
            await RefreshDevicesAsync();
            await RefreshSessionsAsync();
            DashboardMessageText.Text = $"Session started on {device.DisplayName}.";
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

    private async void PauseSessionButton_Click(object sender, RoutedEventArgs e) =>
        await ApplySelectedSessionActionAsync("pause");

    private async void ResumeSessionButton_Click(object sender, RoutedEventArgs e) =>
        await ApplySelectedSessionActionAsync("resume");

    private async void ExtendSessionButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (SessionsGrid.SelectedItem is not SessionRow selected)
        {
            DashboardMessageText.Text = "Select an active session first.";
            return;
        }
        if (selected.Status is not ("Running" or "Paused"))
        {
            DashboardMessageText.Text = "Only an active session can be extended.";
            return;
        }
        if (!int.TryParse(ExtendSessionMinutesBox.Text, NumberStyles.None, CultureInfo.InvariantCulture, out var minutes) ||
            minutes is < 1 or > 1440)
        {
            DashboardMessageText.Text = "Enter a whole number of minutes from 1 to 1440.";
            return;
        }

        var confirm = MessageBox.Show(
            $"Add {minutes} minutes to {selected.DeviceName}? The additional time will be billed at this session's saved hourly rate.",
            "Extend session",
            MessageBoxButton.YesNo,
            MessageBoxImage.Question);
        if (confirm != MessageBoxResult.Yes) return;

        SetBusy(true);
        try
        {
            var updated = await _api.ExtendSessionAsync(selected.SessionId, minutes);
            await RefreshSessionsAsync();
            var plannedMinutes = updated.PlannedDurationMilliseconds.GetValueOrDefault() / 60_000;
            DashboardMessageText.Text = $"Added {minutes} minutes. Planned limit is now {plannedMinutes:N0} minutes from session start.";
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

    private async void EndSessionButton_Click(object sender, RoutedEventArgs e)
    {
        if (SessionsGrid.SelectedItem is not SessionRow selected)
        {
            DashboardMessageText.Text = "Select an active session first.";
            return;
        }

        var confirmation = MessageBox.Show(
            $"End the session on {selected.DeviceName}? The final charge will be calculated by the server.",
            "End session",
            MessageBoxButton.YesNo,
            MessageBoxImage.Warning);

        if (confirmation != MessageBoxResult.Yes)
            return;

        await ApplySelectedSessionActionAsync("end");
    }

    private async Task ApplySelectedSessionActionAsync(string action)
    {
        if (_busy || _api is null) return;
        if (SessionsGrid.SelectedItem is not SessionRow selected)
        {
            DashboardMessageText.Text = "Select an active session first.";
            return;
        }

        if (action == "pause" && selected.Status != "Running" ||
            action == "resume" && selected.Status != "Paused")
        {
            DashboardMessageText.Text = action == "pause"
                ? "Only a running session can be paused."
                : "Only a paused session can be resumed.";
            return;
        }

        SetBusy(true);
        try
        {
            switch (action)
            {
                case "pause":
                    await _api.PauseSessionAsync(selected.SessionId);
                    break;
                case "resume":
                    await _api.ResumeSessionAsync(selected.SessionId);
                    break;
                case "end":
                    await _api.EndSessionAsync(selected.SessionId);
                    break;
            }

            await RefreshDevicesAsync();
            await RefreshSessionsAsync();
            if (action == "end")
                await RefreshCashierAsync();
            DashboardMessageText.Text = action switch
            {
                "pause" => "Session paused.",
                "resume" => "Session resumed.",
                "end" => "Session ended. Payment is waiting in the cashier queue.",
                _ => "Session updated."
            };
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

    private async void ToggleDeviceMaintenanceButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (DevicesGrid.SelectedItem is not DeviceRow device)
        {
            DashboardMessageText.Text = "Select a PC first.";
            return;
        }

        if (device.Status is "Busy" or "PendingApproval")
        {
            DashboardMessageText.Text = "End the active session or finish PC enrollment before changing maintenance mode.";
            return;
        }

        var enable = device.Status != "Maintenance";
        var prompt = enable
            ? $"Place {device.DisplayName} into maintenance? New paid sessions will be blocked until maintenance is disabled."
            : $"Return {device.DisplayName} from maintenance? It will be marked Online only when its last heartbeat is recent.";

        if (MessageBox.Show(prompt, "Device maintenance", MessageBoxButton.YesNo, MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var result = await _api.SetDeviceMaintenanceAsync(device.Id, enable);
            await RefreshDevicesAsync();
            DashboardMessageText.Text = result.Enabled
                ? $"{device.DisplayName} is in maintenance. New sessions are blocked."
                : $"{device.DisplayName} left maintenance and is {result.Status}.";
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

    private async void RestartDeviceButton_Click(object sender, RoutedEventArgs e) =>
        await QueueSelectedDeviceCommandAsync("Restart");

    private async void ShutdownDeviceButton_Click(object sender, RoutedEventArgs e) =>
        await QueueSelectedDeviceCommandAsync("Shutdown");

    private async void CancelShutdownButton_Click(object sender, RoutedEventArgs e) =>
        await QueueSelectedDeviceCommandAsync("CancelShutdown");

    private async Task QueueSelectedDeviceCommandAsync(string commandType)
    {
        if (_busy || _api is null) return;
        if (DevicesGrid.SelectedItem is not DeviceRow device)
        {
            DashboardMessageText.Text = "Select a PC first.";
            return;
        }

        if (device.Status != "Online")
        {
            DashboardMessageText.Text = device.Status == "Busy"
                ? "End the active session before restarting or shutting down this PC."
                : "The selected PC is not online.";
            return;
        }

        var prompt = commandType switch
        {
            "Restart" => $"Restart {device.DisplayName}? Any unsaved work on that PC may be lost.",
            "Shutdown" => $"Shut down {device.DisplayName}? Any unsaved work on that PC may be lost.",
            _ => $"Cancel a pending shutdown on {device.DisplayName}?"
        };

        if (commandType != "CancelShutdown" &&
            MessageBox.Show(prompt, "Confirm PC command", MessageBoxButton.YesNo, MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var queued = await _api.QueueDeviceCommandAsync(device.Id, commandType);
            DashboardMessageText.Text = $"{commandType} queued for {device.DisplayName}.";

            // Wait briefly for the Agent's poll/ack cycle. A disconnected Agent leaves
            // the command Pending and the server expires it automatically.
            for (var attempt = 0; attempt < 8; attempt++)
            {
                await Task.Delay(TimeSpan.FromSeconds(1));
                var recent = await _api.GetRecentDeviceCommandsAsync(device.Id);
                var current = recent.FirstOrDefault(x => x.CommandId == queued.CommandId);
                if (current is null)
                    break;

                if (current.Status is "Completed" or "Failed" or "Expired")
                {
                    DashboardMessageText.Text = $"{commandType}: {current.Status} — {current.ResultMessage ?? current.ResultCode}";
                    break;
                }

                DashboardMessageText.Text = $"{commandType}: {current.Status.ToLowerInvariant()}…";
            }

            await RefreshDevicesAsync();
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
            _sessions.Clear();
            _unpaidSessions.Clear();
            _managedUsers.Clear();
            _auditRows.Clear();
            _games.Clear();
            _lastInvoice = null;
            InvoiceNumberBox.Clear();
            ReceiptStatusText.Text = string.Empty;
            PrintInvoiceButton.IsEnabled = false;
            _refreshTimer.Stop();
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
        SavePricingButton.IsEnabled = !busy;
        UpdateInvoiceActions();
    }

    private static long ToMinorUnits(decimal amount)
    {
        if (amount < 0 || amount > long.MaxValue / 100m)
            throw new InvalidOperationException("The amount is outside the supported range.");

        return checked((long)decimal.Round(amount * 100m, 0, MidpointRounding.AwayFromZero));
    }

    private static string FromMinorUnits(long amountMinor) =>
        (amountMinor / 100m).ToString("0.00", CultureInfo.CurrentCulture);

    private static string SafeMessage(Exception exception) =>
        exception switch
        {
            HttpRequestException { StatusCode: System.Net.HttpStatusCode.Unauthorized } =>
                "Your sign-in or device authorization has expired. Sign in again.",
            HttpRequestException { StatusCode: System.Net.HttpStatusCode.Forbidden } =>
                "Your account does not have permission for this operation.",
            HttpRequestException { StatusCode: System.Net.HttpStatusCode.Conflict } =>
                "The operation conflicts with the current device or session state. Refresh and try again.",
            HttpRequestException { StatusCode: System.Net.HttpStatusCode.BadRequest } http => http.Message,
            HttpRequestException { StatusCode: System.Net.HttpStatusCode.TooManyRequests } http => http.Message,
            HttpRequestException { StatusCode: System.Net.HttpStatusCode.ServiceUnavailable } http => http.Message,
            HttpRequestException { StatusCode: System.Net.HttpStatusCode.InternalServerError } http => http.Message,
            HttpRequestException =>
                "Cannot reach the server. Check the address and local network.",
            TaskCanceledException =>
                "The server did not respond in time.",
            _ => exception.Message
        };
}

public sealed class SessionExpiryAlertRow : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    public SessionExpiryAlertRow(CyberSessionSummary session, DateTimeOffset alertedAt, string? alertedAtText = null)
    {
        SessionId = session.SessionId;
        DeviceId = session.DeviceId;
        DeviceName = session.DeviceName;
        CustomerName = string.IsNullOrWhiteSpace(session.CustomerName) ? "Walk-in" : session.CustomerName;
        AlertedAtText = alertedAtText ?? alertedAt.ToLocalTime().ToString("g");
        Message = "Session is approaching its planned end.";
        UpdateRemaining(session.RemainingMilliseconds);
    }

    public Guid SessionId { get; }
    public Guid DeviceId { get; }
    public string DeviceName { get; }
    public string CustomerName { get; }
    public string AlertedAtText { get; }
    public string Message { get; }
    public string RemainingText { get; private set; } = "—";

    public void UpdateRemaining(long? remainingMilliseconds)
    {
        if (remainingMilliseconds is null)
        {
            RemainingText = "—";
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(RemainingText)));
            return;
        }

        var remaining = TimeSpan.FromMilliseconds(Math.Max(0, remainingMilliseconds.Value));
        RemainingText = $"{(long)remaining.TotalMinutes:N0}m {remaining.Seconds:00}s";
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(RemainingText)));
    }
}

public sealed class DeviceRow : INotifyPropertyChanged
{
    private bool _hasExpiryAlert;
    private string _expiryAlertText = "—";

    public event PropertyChangedEventHandler? PropertyChanged;

    public void SetExpiryAlert(SessionExpiryAlertRow? alert)
    {
        var hasAlert = alert is not null;
        var text = alert is null ? "—" : $"⚠ {alert.RemainingText} left";
        if (_hasExpiryAlert == hasAlert && _expiryAlertText == text)
            return;

        _hasExpiryAlert = hasAlert;
        _expiryAlertText = text;
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(HasExpiryAlert)));
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(ExpiryAlertText)));
    }

    public bool HasExpiryAlert => _hasExpiryAlert;
    public string ExpiryAlertText => _expiryAlertText;

    public DeviceRow(DeviceSummary device)
    {
        Id = device.Id;
        DisplayName = device.DisplayName;
        SessionCleanupPending = device.SessionCleanupPending;
        SessionCleanupStalledAtUtc = device.SessionCleanupStalledAtUtc;
        CleanupError = device.SessionCleanupLastError;
        CleanupText = !device.SessionCleanupPending
            ? "—"
            : device.SessionCleanupStalledAtUtc is { } stalled
                ? $"STALLED • {stalled.ToLocalTime():g}"
                : device.SessionCleanupPendingSinceUtc is { } pending
                    ? $"Cleaning since {pending.ToLocalTime():g}"
                    : "Cleaning data";

        Status = device.Status == "Maintenance"
            ? "Maintenance"
            : device.SessionCleanupStalledAtUtc is not null
                ? "Cleanup stalled"
                : device.SessionCleanupPending ? "Cleaning data" : device.Status;
        MachineName = device.MachineName;
        AgentVersion = device.AgentVersion;
        CpuText = device.CpuUsagePercent is { } cpu ? $"{cpu:0}%" : "—";
        MemoryText = device.MemoryUsedBytes is { } used && device.MemoryTotalBytes is { } total
            ? $"{used / 1_048_576:N0}/{total / 1_048_576:N0} MB"
            : "—";
        LastSeenText = device.LastSeenAtUtc?.ToLocalTime().ToString("g") ?? "Never";
    }

    public Guid Id { get; }
    public string DisplayName { get; }
    public string Status { get; }
    public string MachineName { get; }
    public string AgentVersion { get; }
    public string CpuText { get; }
    public string MemoryText { get; }
    public string LastSeenText { get; }
    public bool SessionCleanupPending { get; }
    public DateTimeOffset? SessionCleanupStalledAtUtc { get; }
    public string CleanupText { get; }
    public string? CleanupError { get; }
}

public sealed class GameRow
{
    public GameRow(CyberGameCatalogItem game)
    {
        GameId = game.GameId;
        Name = game.Name;
        Description = game.Description;
        Category = game.Category;
        SortOrder = game.SortOrder;
        IsEnabled = game.IsEnabled;
        InstalledDeviceCount = game.InstalledDeviceCount;
    }

    public Guid GameId { get; }
    public string Name { get; }
    public string Description { get; }
    public string Category { get; }
    public int SortOrder { get; }
    public bool IsEnabled { get; }
    public int InstalledDeviceCount { get; }
}

public sealed class DevicePeriodReportRow
{
    public DevicePeriodReportRow(CyberDevicePeriodReport report)
    {
        DeviceName = report.DeviceName;
        RevenueText = (report.RevenueMinor / 100m).ToString("N2", CultureInfo.CurrentCulture);
        SessionsCount = report.SessionsCount;
        ActiveHoursText = report.ActiveHours.ToString("N2", CultureInfo.CurrentCulture);
    }

    public string DeviceName { get; }
    public string RevenueText { get; }
    public int SessionsCount { get; }
    public string ActiveHoursText { get; }
}

public sealed class CyberAuditRow
{
    public CyberAuditRow(CyberAuditEntry entry)
    {
        Id = entry.Id;
        ActorDisplayName = entry.ActorDisplayName;
        Action = entry.Action;
        TargetText = $"{entry.TargetType}: {entry.TargetId}";
        DetailsJson = entry.DetailsJson;
        OccurredText = entry.OccurredAtUtc.ToLocalTime().ToString("g");
    }

    public Guid Id { get; }
    public string ActorDisplayName { get; }
    public string Action { get; }
    public string TargetText { get; }
    public string DetailsJson { get; }
    public string OccurredText { get; }
}

public sealed class InvoiceRow
{
    public InvoiceRow(CyberInvoice invoice)
    {
        PaymentId = invoice.PaymentId;
        InvoiceNumber = invoice.InvoiceNumber;
        DeviceName = invoice.DeviceName;
        AmountText = (invoice.AmountMinor / 100m).ToString("N2", CultureInfo.CurrentCulture);
        PaymentMethod = invoice.PaymentMethod;
        PaidAtText = invoice.PaidAtUtc.ToLocalTime().ToString("g");
        Status = invoice.Status;
    }

    public Guid PaymentId { get; }
    public string InvoiceNumber { get; }
    public string DeviceName { get; }
    public string AmountText { get; }
    public string PaymentMethod { get; }
    public string PaidAtText { get; }
    public string Status { get; }
}

public sealed class UnpaidSessionRow
{
    public UnpaidSessionRow(CyberCompletedSession session)
    {
        SessionId = session.SessionId;
        DeviceName = session.DeviceName;
        EndedText = session.EndedAtUtc?.ToLocalTime().ToString("g") ?? "—";
        var active = TimeSpan.FromMilliseconds(Math.Max(0, session.ActiveMilliseconds));
        ActiveText = $"{(long)active.TotalHours:00}:{active.Minutes:00}";
        AmountMinor = session.AmountDueMinor;
        AmountValue = AmountMinor / 100m;
        AmountText = AmountValue.ToString("N2", CultureInfo.CurrentCulture);
    }

    public Guid SessionId { get; }
    public string DeviceName { get; }
    public string EndedText { get; }
    public string ActiveText { get; }
    public long AmountMinor { get; }
    public decimal AmountValue { get; }
    public string AmountText { get; }
}

public sealed class SessionRow
{
    public SessionRow(CyberSessionSummary session)
    {
        SessionId = session.SessionId;
        DeviceName = session.DeviceName;
        CustomerName = string.IsNullOrWhiteSpace(session.CustomerName) ? "Walk-in" : session.CustomerName;
        Status = session.Status;
        var active = TimeSpan.FromMilliseconds(Math.Max(0, session.ActiveMilliseconds));
        ActiveTimeText = $"{(long)active.TotalHours:00}:{active.Minutes:00}:{active.Seconds:00}";
        ChargeText = $"{(session.EstimatedPlayChargeMinor / 100m).ToString("N2", CultureInfo.CurrentCulture)} EGP";
        StartedText = session.StartedAtUtc.ToLocalTime().ToString("g");
    }

    public Guid SessionId { get; }
    public string DeviceName { get; }
    public string CustomerName { get; }
    public string Status { get; }
    public string ActiveTimeText { get; }
    public string ChargeText { get; }
    public string StartedText { get; }
}
