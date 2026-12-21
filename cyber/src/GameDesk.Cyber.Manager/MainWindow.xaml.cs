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
using GameDesk.Cyber.Manager.Presentation;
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
    private bool _refreshingManagedUsers;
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
    private readonly DispatcherTimer _clockTimer = new() { Interval = TimeSpan.FromSeconds(1) };
    private readonly DispatcherTimer _toastTimer = new();
    private List<CyberSessionSummary> _latestSessions = [];
    private string? _pendingToastKind;
    private const string DefaultConnectionError =
        "انقطع الاتصال بالخادم. يتم عرض آخر بيانات تم تحميلها، وستتجدد تلقائياً عند عودة الاتصال.";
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
        ExpiryAlertSettingStatusText.Text = $"الحالي: {_expiryAlertLeadMinutes} دقيقة";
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
        InitializePresentation();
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
            SignedInText.Text = $"{identity.DisplayName} • {ArabicLabels.Translate(identity.Role)}";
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
            LoginErrorText.Text = "تم إنشاء حساب المالك. سجّل الدخول بالبيانات الجديدة.";
            LoginErrorText.Foreground = (Brush)FindResource("SuccessBrush");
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
        LoginErrorText.ClearValue(TextBlock.ForegroundProperty);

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
            SignedInText.Text = $"{login.DisplayName} • {ArabicLabels.Translate(login.Role)}";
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
        SetConnectionState(true);
        await RefreshDashboardAsync();
        _refreshTimer.Start();
    }

    private async void RefreshTimer_Tick(object? sender, EventArgs e)
    {
        if (_busy || _api is null || DashboardView.Visibility != Visibility.Visible)
            return;

        if (_session is { } current && current.ExpiresAtUtc <= DateTimeOffset.UtcNow)
        {
            EndSession(ArabicErrors.SignedOut);
            return;
        }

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
            SetConnectionState(true);
        }
        catch (Exception exception)
        {
            if (IsSessionExpired(exception))
            {
                ManagerLog.Error("session-expired", exception);
                EndSession(ArabicErrors.SignedOut);
            }
            else
            {
                SetConnectionState(false, SafeMessage(exception));
            }
        }
        finally
        {
            SetBusy(false);
        }
    }

    // The Server answers 401 once the token is gone or expired. Retrying can never succeed, so the
    // Manager returns to the login screen instead of showing the same connection error forever.
    private static bool IsSessionExpired(Exception exception) =>
        exception is CyberApiException { StatusCode: System.Net.HttpStatusCode.Unauthorized };

    private async void RefreshButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        SetBusy(true);
        try
        {
            await RefreshDashboardAsync();
            SetConnectionState(true);
            DashboardMessageText.Text = $"تم التحديث {DateTime.Now:t}";
        }
        catch (Exception exception)
        {
            if (IsSessionExpired(exception))
            {
                ManagerLog.Error("session-expired", exception);
                EndSession(ArabicErrors.SignedOut);
            }
            else
            {
                SetConnectionState(false, SafeMessage(exception));
                ShowError(exception);
            }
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
        ApplySessionsToDevices();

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

    private void DevicesGrid_SelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
    {
        UpdateCleanupOverrideButton();
        SyncSessionSelectionToDevice();
    }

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
            DashboardMessageText.Text = "اختر جهازاً تعثّر تنظيفه أولاً.";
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
                Text = "تحققت يدوياً من حذف ملف ويندوز المؤقت الخاص بالعميل من هذا الجهاز.",
                TextWrapping = TextWrapping.Wrap,
                MaxWidth = 460
            },
            Margin = new Thickness(0, 10, 0, 10)
        };
        var confirmButton = new Button
        {
            Content = "تأكيد حذف الملف وإعادة الجهاز للخدمة",
            IsDefault = true,
            IsEnabled = false,
            Style = (Style)FindResource("DangerButton")
        };
        var cancelButton = new Button
        {
            Content = "إلغاء",
            IsCancel = true,
            Style = (Style)FindResource("SecondaryButton"),
            Margin = new Thickness(8, 0, 0, 0)
        };
        var dialog = new Window
        {
            Title = $"حل مشكلة التنظيف • {device.DisplayName}",
            Owner = this,
            FlowDirection = FlowDirection.RightToLeft,
            Background = (Brush)FindResource("BackgroundBrush"),
            Foreground = (Brush)FindResource("TextPrimaryBrush"),
            FontFamily = (FontFamily)FindResource("UiFont"),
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
                        Text = "لم يتمكن الـ Agent من تأكيد حذف الملف المؤقت الخاص بالعميل.",
                        TextWrapping = TextWrapping.Wrap,
                        FontWeight = FontWeights.Bold,
                        Margin = new Thickness(0, 0, 0, 7)
                    },
                    new TextBlock
                    {
                        Text = $"آخر خطأ: {device.CleanupError ?? "لم يتم الإبلاغ عن تفاصيل الخطأ."}",
                        TextWrapping = TextWrapping.Wrap,
                        MaxWidth = 480,
                        Margin = new Thickness(0, 0, 0, 12)
                    },
                    new TextBlock
                    {
                        Text = "لا تتابع قبل أن تفحص الجهاز بنفسك وتحذف الملف المؤقت يدوياً إن كان لا يزال موجوداً.",
                        TextWrapping = TextWrapping.Wrap,
                        MaxWidth = 480,
                        Foreground = (Brush)FindResource("DangerBrush"),
                        Margin = new Thickness(0, 0, 0, 8)
                    },
                    new TextBlock { Text = "السبب (من 10 إلى 500 حرف):", Margin = new Thickness(0, 0, 0, 4) },
                    reasonBox,
                    verifiedBox,
                    new StackPanel
                    {
                        Orientation = Orientation.Horizontal,
                        HorizontalAlignment = HorizontalAlignment.Left,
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
                $"تمت إعادة {device.DisplayName} للخدمة بعد التحقق اليدوي من حذف الملف المؤقت. سُجّل هذا الإجراء في سجل العمليات.";
        }
        catch (Exception exception)
        {
            ShowError(exception);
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
        CustomerListStatusText.Text = $"{_customers.Count:N0} عميل محفوظ";
        if (CustomersGrid.SelectedItem is null)
        {
            _customerHistory.Clear();
            CustomerHistoryTitleText.Text = "اختر عميلاً لعرض سجل جلساته";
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
                $"{history.Name} • {history.PhoneNumber ?? "بدون رقم هاتف"} • {history.Sessions.Count:N0} جلسة";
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
        var previousSessionId = (SessionsGrid.SelectedItem as SessionRow)?.SessionId;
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
                _sessionAlerts.Add(new SessionExpiryAlertRow(session, DateTimeOffset.Now, "تم التنبيه سابقاً"));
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

        _latestSessions = sessions.ToList();
        _sessions.Clear();
        foreach (var session in sessions)
            _sessions.Add(new SessionRow(session));

        SessionAlertsEmptyText.Visibility = _sessionAlerts.Count == 0
            ? Visibility.Visible
            : Visibility.Collapsed;
        ApplySessionsToDevices();
        RestoreSessionSelection(previousSessionId);
    }

    private async Task RefreshCashierAsync()
    {
        if (_api is null) return;

        var shift = await _api.GetCurrentShiftAsync();
        CashierShiftStatusText.Text = shift.IsOpen
            ? $"مفتوحة • {shift.OpenedAtUtc?.ToLocalTime():g}"
            : "لا توجد وردية مفتوحة";
        CashierShiftSummaryText.Text = shift.IsOpen
            ? $"فتحها {shift.OpenedBy}. المتوقع في الدرج: {FromMinorUnits(shift.ExpectedCashMinor)} ج.م " +
              $"(مبيعات نقدية {FromMinorUnits(shift.CashPaymentsMinor)} − مصروفات نقدية {FromMinorUnits(shift.CashExpensesMinor)} + عهدة البداية {FromMinorUnits(shift.OpeningFloatMinor)})."
            : "افتح وردية قبل استلام المدفوعات أو تسجيل المصروفات.";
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
            CheckoutSelectionText.Text = "لا توجد جلسات منتهية بانتظار التحصيل.";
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
            ? "اختر فاتورة مدفوعة."
            : $"{selected.InvoiceNumber} • {selected.DeviceName} • {selected.AmountText} ج.م • {ArabicLabels.Translate(selected.Status)}";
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
            InvoiceAdjustmentStatusText.Text = "اختر فاتورة مدفوعة أولاً.";
            return;
        }

        var reason = InvoiceAdjustmentReasonBox.Text.Trim();
        if (reason.Length is < 3 or > 500)
        {
            InvoiceAdjustmentStatusText.Text = "اكتب سبباً من 3 إلى 500 حرف.";
            return;
        }

        if (GdMessageBox.Show(this, 
                $"هل أنت متأكد من {(refund ? "استرداد" : "إلغاء")} الفاتورة {selected.InvoiceNumber} بمبلغ {selected.AmountText} ج.م؟\nالسبب: {reason}",
                refund ? "تأكيد استرداد الفاتورة" : "تأكيد إلغاء الفاتورة",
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
                ? $"تم استرداد الفاتورة {result.InvoiceNumber} • {FromMinorUnits(result.AmountMinor)} ج.م."
                : $"تم إلغاء الفاتورة {result.InvoiceNumber}.";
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
            SaveGameButton.Content = "إنشاء لعبة";
            return;
        }

        GameNameBox.Text = game.Name;
        GameCategoryBox.Text = game.Category;
        GameDescriptionBox.Text = game.Description;
        GameSortOrderBox.Text = game.SortOrder.ToString(CultureInfo.InvariantCulture);
        GameEnabledCheckBox.IsChecked = game.IsEnabled;
        SaveGameButton.Content = "حفظ التعديلات";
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
                    ? $"تمت المراجعة في {reviewedAt.LocalDateTime:yyyy-MM-dd HH:mm} (على هذا الجهاز)"
                    : "محظور: راجع ملفات الحفظ والكاش الخاصة باللعبة على هذا الجهاز قبل تشغيلها للعملاء.";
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
            "تغيّرت إعدادات التشغيل. احفظها، وافحص مسارات بيانات اللعبة مرة أخرى، ثم اعتمد مراجعة جديدة.";
    }

    private async void SaveGameButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (!TryParseWhole(GameSortOrderBox.Text, out var sortOrder) ||
            sortOrder < 0)
        {
            GameEditorMessageText.Text = "ترتيب العرض يجب أن يكون عدداً صحيحاً صفراً أو أكبر.";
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
                GameEditorMessageText.Text = "تم إنشاء اللعبة.";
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
                GameEditorMessageText.Text = "تم حفظ بيانات اللعبة.";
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
            GameDepotStatusText.Text = "اختر لعبة لإدارة إصداراتها.";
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
                ? "لا توجد إصدارات منشورة بعد. ارفع حزمة ZIP مرة واحدة ثم وزّعها على كل الأجهزة المهيأة."
                : $"{_gameReleases.Count} إصدار منشور • {_gameDeployments.Count(x => x.Status == "Completed")} توزيع مكتمل • {_gameDeployments.Count(x => x.Status is "Queued" or "Downloading")} قيد الانتظار.";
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
            Title = "اختر حزمة تحديث اللعبة",
            Filter = "حزم الألعاب ZIP (*.zip)|*.zip",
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
            GameDepotStatusText.Text = "اختر لعبة قبل رفع إصدار.";
            return;
        }

        var version = GameReleaseVersionBox.Text.Trim();
        if (string.IsNullOrWhiteSpace(version))
        {
            GameDepotStatusText.Text = "أدخل رقم إصدار مثل 1.2.0.";
            return;
        }

        var packagePath = GameReleasePackagePathBox.Text.Trim();
        if (!File.Exists(packagePath))
        {
            GameDepotStatusText.Text = "اختر ملف ZIP موجوداً.";
            return;
        }

        var channel = (GameReleaseChannelBox.SelectedItem as System.Windows.Controls.ComboBoxItem)?.Content?.ToString()
            ?? "stable";

        SetBusy(true);
        GameDepotStatusText.Text = "جارٍ رفع الإصدار إلى الخادم المركزي...";
        try
        {
            var release = await _api.UploadGameReleaseAsync(game.GameId, version, channel, packagePath);
            GameDepotStatusText.Text = $"تم رفع الإصدار {release.Version} والتحقق منه. جارٍ جدولة التوزيع على كل الأجهزة المهيأة...";
            var deployments = await _api.DeployGameReleaseAsync(game.GameId, release.ReleaseId);
            await RefreshGameDepotAsync();
            GameDepotStatusText.Text = $"تم نشر الإصدار {release.Version}. جُدول التوزيع على {deployments.Count} جهاز، وسيثبّته الـ Agent عندما يكون كل جهاز خاملاً.";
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
            GameDepotStatusText.Text = "اختر لعبة وأحد إصداراتها المنشورة.";
            return;
        }

        SetBusy(true);
        try
        {
            var deployments = await _api.DeployGameReleaseAsync(game.GameId, release.ReleaseId);
            await RefreshGameDepotAsync();
            GameDepotStatusText.Text = $"تمت جدولة الإصدار {release.Version} على {deployments.Count} جهاز مهيأ.";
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
            GameEditorMessageText.Text = "اختر لعبة قبل إعداد تثبيتها.";
            return;
        }
        if (GameTargetDeviceBox.SelectedItem is not DeviceRow device)
        {
            GameEditorMessageText.Text = "اختر الجهاز المستهدف.";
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
                    ? $"تم حفظ إعداد التثبيت لـ {device.DisplayName}، ومراجعة خصوصية بيانات العملاء مفعّلة."
                    : $"تم حفظ إعداد التثبيت لـ {device.DisplayName}. يظل تشغيل اللعبة للعملاء محظوراً حتى تكتمل مراجعة الخصوصية لهذا الجهاز.";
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
            ? "التسعير مضبوط. يمكن بدء الجلسات."
            : "حدد سعر ساعة أكبر من صفر قبل بدء الجلسات.";
        PricingStatusText.Foreground = pricing.IsConfigured
            ? (Brush)FindResource("TextSecondaryBrush")
            : (Brush)FindResource("WarningBrush");
    }

    private void SaveExpiryAlertSettingButton_Click(object sender, RoutedEventArgs e)
    {
        if (!TryParseWhole(ExpiryAlertLeadMinutesBox.Text, out var minutes) || minutes is < 0 or > 60)
        {
            ExpiryAlertSettingStatusText.Text = "أدخل عدداً صحيحاً من 0 إلى 60. الصفر يعطّل التنبيهات.";
            return;
        }

        try
        {
            _preferencesStore.SaveExpiryAlertLeadMinutes(minutes);
            _expiryAlertLeadMinutes = minutes;
            ExpiryAlertSettingStatusText.Text = minutes == 0
                ? "التنبيهات معطّلة"
                : $"تم الحفظ • قبل نهاية الجلسة بـ {minutes} دقيقة";
            DashboardMessageText.Text = "تم حفظ إعداد تنبيه انتهاء الجلسة.";
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            ExpiryAlertSettingStatusText.Text = "تعذر حفظ هذا الإعداد على هذا الجهاز.";
        }
    }

    private async void SavePricingButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        SetBusy(true);
        try
        {
            if (!TryParseAmount(HourlyRateBox.Text, out var hourlyRate) ||
                hourlyRate <= 0)
                throw new InvalidOperationException("أدخل سعر ساعة صحيحاً أكبر من صفر.");

            if (!TryParseAmount(MinimumChargeBox.Text, out var minimumCharge) ||
                minimumCharge < 0)
                throw new InvalidOperationException("أدخل حداً أدنى للحساب صحيحاً (صفر أو أكبر).");

            if (!TryParseWhole(RoundingMinutesBox.Text, out var roundingMinutes) ||
                roundingMinutes is < 1 or > 60)
                throw new InvalidOperationException("التقريب يجب أن يكون من 1 إلى 60 دقيقة.");

            await _api.UpdatePricingAsync(
                ToMinorUnits(hourlyRate),
                ToMinorUnits(minimumCharge),
                checked(roundingMinutes * 60_000L),
                "Nearest");

            await RefreshPricingAsync();
            DashboardMessageText.Text = "تم حفظ التسعير بنجاح.";
        }
        catch (Exception exception)
        {
            ShowError(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void OpenShiftButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (!TryParseAmount(OpeningFloatBox.Text, out var openingFloat) ||
            openingFloat < 0)
        {
            ShowToast("أدخل عهدة بداية صحيحة.", "Warning");
            return;
        }

        SetBusy(true);
        try
        {
            await _api.OpenShiftAsync(ToMinorUnits(openingFloat));
            await RefreshCashierAsync();
            DashboardMessageText.Text = "تم فتح وردية الكاشير.";
        }
        catch (Exception exception)
        {
            ShowError(exception);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void CloseShiftButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (!TryParseAmount(CountedCashBox.Text, out var countedCash) ||
            countedCash < 0)
        {
            DashboardMessageText.Text = "أدخل النقدية الفعلية التي عددتها في الدرج.";
            return;
        }

        if (GdMessageBox.Show(this, 
                "إغلاق الوردية الحالية بالمبلغ الذي عددته؟ لا يمكن التراجع عن هذا الإجراء.",
                "إغلاق وردية الكاشير",
                MessageBoxButton.YesNo,
                MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var closed = await _api.CloseShiftAsync(ToMinorUnits(countedCash));
            var difference = closed.CashDifferenceMinor.GetValueOrDefault();
            DashboardMessageText.Text =
                $"تم إغلاق الوردية. فرق الدرج: {FromMinorUnits(difference)} ج.م.";
            await RefreshCashierAsync();
        }
        catch (Exception exception)
        {
            ShowError(exception);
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
            $"{selected.DeviceName} • مدة اللعب {selected.ActiveText} • المستحق {selected.AmountText} ج.م.";
        ReceivedAmountBox.Text = selected.AmountValue.ToString("0.00", CultureInfo.CurrentCulture);
    }

    private async void CheckoutButton_Click(object sender, RoutedEventArgs e)
    {
        if (_busy || _api is null) return;
        if (UnpaidSessionsGrid.SelectedItem is not UnpaidSessionRow selected)
        {
            ReceiptStatusText.Text = "اختر جلسة منتهية بانتظار التحصيل أولاً.";
            return;
        }

        if (!TryParseAmount(ReceivedAmountBox.Text, out var received) ||
            received < 0)
        {
            ReceiptStatusText.Text = "أدخل مبلغاً مستلماً صحيحاً.";
            return;
        }

        var method = (PaymentMethodBox.SelectedItem as System.Windows.Controls.ComboBoxItem)?.Content?.ToString() ?? "Cash";
        if (GdMessageBox.Show(this, 
                $"تحصيل {FromMinorUnits(selected.AmountMinor)} ج.م عن {selected.DeviceName} ({ArabicLabels.Translate(method)})؟",
                "تأكيد التحصيل",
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
                $"الفاتورة {invoice.InvoiceNumber}\nالمدفوع: {FromMinorUnits(invoice.AmountMinor)} ج.م • " +
                $"المستلم: {FromMinorUnits(invoice.ReceivedMinor)} ج.م • الباقي: {FromMinorUnits(invoice.ChangeMinor)} ج.م";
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
            ReceiptStatusText.Text = "أدخل رقم الفاتورة لاسترجاعها.";
            return;
        }

        SetBusy(true);
        try
        {
            _lastInvoice = await _api.GetInvoiceAsync(invoiceNumber);
            PrintInvoiceButton.IsEnabled = true;
            ReceiptStatusText.Text =
                $"الفاتورة {_lastInvoice.InvoiceNumber}\nالمدفوع: {FromMinorUnits(_lastInvoice.AmountMinor)} ج.م • " +
                $"طريقة الدفع: {ArabicLabels.Translate(_lastInvoice.PaymentMethod)} • الكاشير: {_lastInvoice.CashierDisplayName}";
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
            ReceiptStatusText.Text = "حمّل فاتورة أو أنشئ واحدة قبل الطباعة.";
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
            FontFamily = new FontFamily("Segoe UI, Tahoma"),
            FlowDirection = FlowDirection.RightToLeft,
            FontSize = 12
        };

        document.Blocks.Add(new Paragraph(new Run("GAMEDESK CYBER"))
        {
            TextAlignment = TextAlignment.Center,
            FontSize = 18,
            FontWeight = FontWeights.Bold,
            Margin = new Thickness(0, 0, 0, 4)
        });
        document.Blocks.Add(new Paragraph(new Run("إيصال دفع جلسة"))
        {
            TextAlignment = TextAlignment.Center,
            FontSize = 11,
            Margin = new Thickness(0, 0, 0, 16)
        });
        document.Blocks.Add(new Paragraph(new Run($"الفاتورة: {invoice.InvoiceNumber}")));
        document.Blocks.Add(new Paragraph(new Run($"التاريخ: {invoice.PaidAtUtc.ToLocalTime():g}")));
        document.Blocks.Add(new Paragraph(new Run($"الجهاز: {invoice.DeviceName}")));
        document.Blocks.Add(new Paragraph(new Run($"الجلسة: {invoice.SessionStartedAtUtc.ToLocalTime():g} - {invoice.SessionEndedAtUtc.ToLocalTime():g}")));
        document.Blocks.Add(new Paragraph(new Run($"مدة اللعب: {durationText}")));
        document.Blocks.Add(new Paragraph(new Run($"طريقة الدفع: {ArabicLabels.Translate(invoice.PaymentMethod)}")));
        document.Blocks.Add(new Paragraph(new Run($"المبلغ: {FromMinorUnits(invoice.AmountMinor):N2} ج.م"))
        {
            FontSize = 15,
            FontWeight = FontWeights.Bold,
            Margin = new Thickness(0, 12, 0, 4)
        });
        document.Blocks.Add(new Paragraph(new Run($"المستلم: {FromMinorUnits(invoice.ReceivedMinor):N2} ج.م")));
        document.Blocks.Add(new Paragraph(new Run($"الباقي: {FromMinorUnits(invoice.ChangeMinor):N2} ج.م")));
        document.Blocks.Add(new Paragraph(new Run($"الكاشير: {invoice.CashierDisplayName}")));
        document.Blocks.Add(new Paragraph(new Run("شكراً لزيارتكم."))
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
        if (!TryParseAmount(ExpenseAmountBox.Text, out var amount) ||
            amount <= 0)
        {
            ExpenseStatusText.Text = "أدخل مبلغ مصروف أكبر من صفر.";
            return;
        }

        var description = ExpenseDescriptionBox.Text.Trim();
        var method = (ExpenseMethodBox.SelectedItem as System.Windows.Controls.ComboBoxItem)?.Content?.ToString() ?? "Cash";
        SetBusy(true);
        try
        {
            var expense = await _api.AddExpenseAsync(description, method, ToMinorUnits(amount));
            ExpenseStatusText.Text = $"تم تسجيل المصروف «{expense.Description}»: {FromMinorUnits(expense.AmountMinor)} ج.م.";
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
            PeriodReportSummaryText.Text = "اختر نطاق تواريخ صحيحاً (تاريخ البداية لا يجب أن يكون بعد تاريخ النهاية).";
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
                $"الإيراد: {FromMinorUnits(report.TotalRevenueMinor):N2} ج.م  •  " +
                $"المرتجعات: {FromMinorUnits(report.TotalRefundsMinor):N2} ج.م  •  " +
                $"الصافي: {FromMinorUnits(report.NetRevenueMinor):N2} ج.م  •  " +
                $"الجلسات: {report.SessionsCount:N0}";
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
            PeriodReportSummaryText.Text = "اعرض تقرير الفترة قبل التصدير.";
            return;
        }

        var dialog = new SaveFileDialog
        {
            Title = "تصدير ملخص الفترة",
            Filter = "ملفات CSV (*.csv)|*.csv",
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
                CsvNumber(report.TotalRevenueMinor / 100m),
                CsvNumber(report.TotalRefundsMinor / 100m),
                CsvNumber(report.NetRevenueMinor / 100m),
                report.SessionsCount.ToString(CultureInfo.InvariantCulture))
        });
        try
        {
            File.WriteAllText(dialog.FileName, csv + Environment.NewLine, new System.Text.UTF8Encoding(true));
            PeriodReportSummaryText.Text = $"تم تصدير الملخص إلى {dialog.FileName}";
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
            PeriodReportSummaryText.Text = "اعرض تقرير الفترة قبل التصدير.";
            return;
        }

        var dialog = new SaveFileDialog
        {
            Title = "تصدير تقرير الأجهزة",
            Filter = "ملفات CSV (*.csv)|*.csv",
            FileName = $"cyber-devices-{report.FromDate:yyyyMMdd}-{report.ToDate:yyyyMMdd}.csv",
            DefaultExt = ".csv",
            AddExtension = true
        };
        if (dialog.ShowDialog(this) != true) return;

        var rows = new List<string> { "Device,NetRevenueEGP,Sessions,ActiveHours" };
        rows.AddRange(report.Devices.Select(device => string.Join(",",
            CsvField(device.DeviceName),
            CsvNumber(device.RevenueMinor / 100m),
            device.SessionsCount.ToString(CultureInfo.InvariantCulture),
            device.ActiveHours.ToString("0.00", CultureInfo.InvariantCulture))));
        try
        {
            File.WriteAllText(dialog.FileName, string.Join(Environment.NewLine, rows) + Environment.NewLine,
                new System.Text.UTF8Encoding(true));
            PeriodReportSummaryText.Text = $"تم تصدير تقرير الأجهزة إلى {dialog.FileName}";
        }
        catch (Exception exception)
        {
            PeriodReportSummaryText.Text = SafeMessage(exception);
        }
    }

    // A number is never spreadsheet-formula text: a negative net revenue must stay a number in Excel.
    private static string CsvNumber(decimal value) =>
        value.ToString("0.00", CultureInfo.InvariantCulture);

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
            DailyReportText.Text = "اختر تاريخ التقرير.";
            return;
        }

        SetBusy(true);
        try
        {
            var report = await _api.GetDailyReportAsync(DateOnly.FromDateTime(selectedDate));
            DailyReportText.Text =
                $"المبيعات: {FromMinorUnits(report.TotalSalesMinor)} ج.م " +
                $"(نقدي {FromMinorUnits(report.CashSalesMinor)}، بطاقة {FromMinorUnits(report.CardSalesMinor)}، " +
                $"محفظة {FromMinorUnits(report.WalletSalesMinor)}، تحويل {FromMinorUnits(report.TransferSalesMinor)}) • " +
                $"المرتجعات: {FromMinorUnits(report.TotalRefundsMinor)} ج.م • الملغاة: {FromMinorUnits(report.TotalCancelledMinor)} ج.م • " +
                $"المصروفات: {FromMinorUnits(report.TotalExpensesMinor)} ج.م • " +
                $"الصافي: {FromMinorUnits(report.NetRevenueMinor)} ج.م • " +
                $"الجلسات المدفوعة: {report.PaidSessionsCount:N0}.";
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

        // Re-selecting the same row after a refresh must not refill the form: that would erase a
        // password or edit the operator is typing.
        _refreshingManagedUsers = true;
        try
        {
            _managedUsers.Clear();
            foreach (var user in users)
                _managedUsers.Add(user);

            ManagedUsersGrid.SelectedItem = selectedId is { } id
                ? _managedUsers.FirstOrDefault(x => x.Id == id)
                : null;
        }
        finally
        {
            _refreshingManagedUsers = false;
        }
    }

    private async Task RefreshAuditAsync()
    {
        if (_api is null) return;

        var entries = await _api.GetAuditEntriesAsync(100);
        _auditRows.Clear();
        foreach (var entry in entries)
        {
            var resolvedName = entry.TargetType switch
            {
                "device" => _devices.FirstOrDefault(x => SameId(x.Id, entry.TargetId))?.DisplayName,
                "user" => _managedUsers.FirstOrDefault(x => SameId(x.Id, entry.TargetId))?.UserName,
                _ => null
            };
            _auditRows.Add(new CyberAuditRow(
                entry,
                AuditPresenter.Target(entry.TargetType, entry.TargetId, resolvedName)));
        }
    }

    private static bool SameId(Guid id, string text) =>
        string.Equals(id.ToString("D"), text, StringComparison.OrdinalIgnoreCase);

    private void ManagedUsersGrid_SelectionChanged(
        object sender,
        System.Windows.Controls.SelectionChangedEventArgs e)
    {
        if (_refreshingManagedUsers || ManagedUsersGrid.SelectedItem is not CyberManagedUser user)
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
        ManagedUserStatusText.Text = $"تعديل {user.DisplayName} ({ArabicLabels.Translate(user.Role)}).";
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
        ManagedUserStatusText.Text = "أدخل بيانات الحساب الجديد.";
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
                "أدخل اسم مستخدم (3–40 حرفاً) واسماً معروضاً (2–120 حرفاً) وكلمة مرور لا تقل عن 12 حرفاً.";
            return;
        }

        if (GdMessageBox.Show(this, 
                $"إنشاء حساب {ArabicLabels.Translate(role)} باسم '{userName}'؟",
                "إنشاء مستخدم",
                MessageBoxButton.YesNo,
                MessageBoxImage.Question) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var created = await _api.CreateManagedUserAsync(userName, displayName, password, role);
            ManagedUserPasswordBox.Clear();
            ManagedUserStatusText.Text = $"تم إنشاء {created.DisplayName} ({ArabicLabels.Translate(created.Role)}).";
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
            ManagedUserStatusText.Text = "اختر حساباً موجوداً أولاً.";
            return;
        }

        var displayName = ManagedUserDisplayNameBox.Text.Trim();
        if (displayName.Length is < 2 or > 120)
        {
            ManagedUserStatusText.Text = "الاسم المعروض يجب أن يكون من 2 إلى 120 حرفاً.";
            return;
        }

        var role = SelectedManagedRole();
        var enabled = ManagedUserEnabledBox.IsChecked == true;
        if (GdMessageBox.Show(this, 
                $"حفظ التعديلات على '{selected.UserName}'؟ تُلغى جلسات الدخول الحالية عند تغيير الدور أو حالة التفعيل.",
                "تعديل مستخدم",
                MessageBoxButton.YesNo,
                MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var saved = await _api.UpdateManagedUserAsync(
                selected.Id, displayName, role, enabled);
            ManagedUserStatusText.Text = $"تم حفظ {saved.DisplayName}.";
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
            ManagedUserStatusText.Text = "اختر حساباً قبل إعادة تعيين كلمة مروره.";
            return;
        }

        var newPassword = ManagedUserPasswordBox.Password;
        if (newPassword.Length is < 12 or > 256)
        {
            ManagedUserStatusText.Text = "كلمة المرور يجب ألا تقل عن 12 حرفاً.";
            return;
        }

        if (GdMessageBox.Show(this, 
                $"إعادة تعيين كلمة مرور '{selected.UserName}'؟ سيتم إلغاء كل جلسات دخول هذا المستخدم.",
                "إعادة تعيين كلمة المرور",
                MessageBoxButton.YesNo,
                MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            await _api.ResetManagedUserPasswordAsync(selected.Id, newPassword);
            ManagedUserPasswordBox.Clear();
            ManagedUserStatusText.Text = $"تمت إعادة تعيين كلمة مرور {selected.UserName}.";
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
            DashboardMessageText.Text = "اختر جهازاً قبل بدء الجلسة.";
            return;
        }

        if (!string.Equals(device.Status, "Online", StringComparison.Ordinal))
        {
            DashboardMessageText.Text = "يجب أن يكون الجهاز المختار متصلاً ومتاحاً.";
            return;
        }

        if (!TryParseWhole(NewSessionMinutesBox.Text, out var minutes) ||
            minutes is < 0 or > 1_440)
        {
            DashboardMessageText.Text = "أدخل مدة جلسة من 0 إلى 1440 دقيقة. استخدم 0 لجلسة مفتوحة.";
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
            DashboardMessageText.Text = $"تم بدء الجلسة على {device.DisplayName}.";
        }
        catch (Exception exception)
        {
            ShowError(exception);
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
            DashboardMessageText.Text = "اختر جلسة نشطة أولاً.";
            return;
        }
        if (selected.Status is not ("Running" or "Paused"))
        {
            DashboardMessageText.Text = "يمكن تمديد الجلسة النشطة فقط.";
            return;
        }
        if (!TryParseWhole(ExtendSessionMinutesBox.Text, out var minutes) ||
            minutes is < 1 or > 1440)
        {
            DashboardMessageText.Text = "أدخل عدداً صحيحاً من الدقائق بين 1 و1440.";
            return;
        }

        var confirm = GdMessageBox.Show(this, 
            $"إضافة {minutes} دقيقة إلى {selected.DeviceName}؟ ستُحسب الدقائق الإضافية بسعر الساعة المحفوظ لهذه الجلسة.",
            "تمديد الجلسة",
            MessageBoxButton.YesNo,
            MessageBoxImage.Question);
        if (confirm != MessageBoxResult.Yes) return;

        SetBusy(true);
        try
        {
            var updated = await _api.ExtendSessionAsync(selected.SessionId, minutes);
            await RefreshSessionsAsync();
            var plannedMinutes = updated.PlannedDurationMilliseconds.GetValueOrDefault() / 60_000;
            DashboardMessageText.Text = $"تمت إضافة {minutes} دقيقة. الحد المخطط للجلسة أصبح {plannedMinutes:N0} دقيقة من بدايتها.";
        }
        catch (Exception exception)
        {
            ShowError(exception);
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
            DashboardMessageText.Text = "اختر جلسة نشطة أولاً.";
            return;
        }

        var confirmation = GdMessageBox.Show(this, 
            $"إنهاء الجلسة على {selected.DeviceName}؟ سيحسب الخادم المبلغ النهائي.",
            "إنهاء الجلسة",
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
            DashboardMessageText.Text = "اختر جلسة نشطة أولاً.";
            return;
        }

        if (action == "pause" && selected.Status != "Running" ||
            action == "resume" && selected.Status != "Paused")
        {
            DashboardMessageText.Text = action == "pause"
                ? "يمكن الإيقاف المؤقت للجلسة قيد التشغيل فقط."
                : "يمكن استئناف الجلسة المتوقفة مؤقتاً فقط.";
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
                "pause" => "تم إيقاف الجلسة مؤقتاً.",
                "resume" => "تم استئناف الجلسة.",
                "end" => "تم إنهاء الجلسة. الدفع بانتظار التحصيل في شاشة الكاشير.",
                _ => "تم تحديث الجلسة."
            };
        }
        catch (Exception exception)
        {
            ShowError(exception);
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
            DashboardMessageText.Text = "اختر جهازاً أولاً.";
            return;
        }

        if (device.Status is "Busy" or "PendingApproval")
        {
            DashboardMessageText.Text = "أنهِ الجلسة النشطة أو أكمل تسجيل الجهاز قبل تغيير وضع الصيانة.";
            return;
        }

        var enable = device.Status != "Maintenance";
        var prompt = enable
            ? $"وضع {device.DisplayName} في الصيانة؟ سيتم منع الجلسات الجديدة حتى تُلغى الصيانة."
            : $"إخراج {device.DisplayName} من الصيانة؟ سيظهر متاحاً فقط إذا كان آخر اتصال له حديثاً.";

        if (GdMessageBox.Show(this, prompt, "صيانة الجهاز", MessageBoxButton.YesNo, MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var result = await _api.SetDeviceMaintenanceAsync(device.Id, enable);
            await RefreshDevicesAsync();
            DashboardMessageText.Text = result.Enabled
                ? $"تم وضع {device.DisplayName} في الصيانة. الجلسات الجديدة موقوفة."
                : $"خرج {device.DisplayName} من الصيانة وحالته {ArabicLabels.Translate(result.Status)}.";
        }
        catch (Exception exception)
        {
            ShowError(exception);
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
            DashboardMessageText.Text = "اختر جهازاً أولاً.";
            return;
        }

        if (device.Status != "Online")
        {
            DashboardMessageText.Text = device.Status == "Busy"
                ? "أنهِ الجلسة النشطة قبل إعادة تشغيل الجهاز أو إيقافه."
                : "الجهاز المختار غير متصل.";
            return;
        }

        var commandLabel = commandType switch
        {
            "Restart" => "إعادة التشغيل",
            "Shutdown" => "إيقاف التشغيل",
            _ => "إلغاء إيقاف التشغيل"
        };

        var prompt = commandType switch
        {
            "Restart" => $"إعادة تشغيل {device.DisplayName}؟ قد يضيع أي عمل غير محفوظ على الجهاز.",
            "Shutdown" => $"إيقاف تشغيل {device.DisplayName}؟ قد يضيع أي عمل غير محفوظ على الجهاز.",
            _ => $"إلغاء إيقاف التشغيل المعلّق على {device.DisplayName}؟"
        };

        if (commandType != "CancelShutdown" &&
            GdMessageBox.Show(this, prompt, "تأكيد أمر الجهاز", MessageBoxButton.YesNo, MessageBoxImage.Warning) != MessageBoxResult.Yes)
            return;

        SetBusy(true);
        try
        {
            var queued = await _api.QueueDeviceCommandAsync(device.Id, commandType);
            DashboardMessageText.Text = $"{commandLabel}: تمت الجدولة للجهاز {device.DisplayName}.";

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
                    DashboardMessageText.Text = $"{commandLabel}: {ArabicLabels.Translate(current.Status)} — {current.ResultMessage ?? current.ResultCode}";
                    break;
                }

                DashboardMessageText.Text = $"{commandLabel}: {ArabicLabels.Translate(current.Status)}…";
            }

            await RefreshDevicesAsync();
        }
        catch (Exception exception)
        {
            ShowError(exception);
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
            PairingCodeText.Text = invitation.Code;
            DashboardMessageText.Text = $"ينتهي الكود الساعة {invitation.ExpiresAtUtc.ToLocalTime():t}";
        }
        catch (Exception exception)
        {
            ShowError(exception);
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
            EndSession(null);
            SetBusy(false);
        }
    }

    // Clears everything tied to the signed-in account and returns to the login screen.
    private void EndSession(string? loginMessage)
    {
        _refreshTimer.Stop();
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
        PairingCodeText.Text = string.Empty;
        ConnectionErrorBanner.Visibility = Visibility.Collapsed;
        HideToast();
        DashboardView.Visibility = Visibility.Collapsed;
        ShowLogin();
        if (!string.IsNullOrEmpty(loginMessage))
            LoginErrorText.Text = loginMessage;
    }

    // ------------------------------------------------------------------
    // Presentation helpers. They only drive visuals: no API call, command or business rule lives here.
    // ------------------------------------------------------------------
    private void InitializePresentation()
    {
        _clockTimer.Tick += (_, _) =>
        {
            if (DashboardView.Visibility != Visibility.Visible)
                return;
            foreach (var device in _devices)
                device.Tick();
        };
        _clockTimer.Start();

        _toastTimer.Tick += (_, _) => HideToast();
        ToastHost.MouseLeftButtonUp += (_, _) => HideToast();
        DependencyPropertyDescriptor
            .FromProperty(TextBlock.TextProperty, typeof(TextBlock))
            .AddValueChanged(DashboardMessageText, (_, _) => PresentToast());

        // The device actions use SessionsGrid.SelectedItem, so keep it aligned with the device on screen.
        MainTabs.SelectionChanged += (_, e) =>
        {
            if (ReferenceEquals(e.OriginalSource, MainTabs) && ReferenceEquals(MainTabs.SelectedItem, DevicesTab))
                SyncSessionSelectionToDevice();
        };

        Closed += (_, _) =>
        {
            _clockTimer.Stop();
            _toastTimer.Stop();
        };
    }

    private void ApplySessionsToDevices()
    {
        var sessionByDevice = new Dictionary<Guid, CyberSessionSummary>();
        foreach (var session in _latestSessions)
            sessionByDevice[session.DeviceId] = session;
        var alertByDevice = new Dictionary<Guid, SessionExpiryAlertRow>();
        foreach (var alert in _sessionAlerts)
            alertByDevice.TryAdd(alert.DeviceId, alert);

        foreach (var device in _devices)
        {
            device.SetSession(sessionByDevice.GetValueOrDefault(device.Id));
            device.SetExpiryAlert(alertByDevice.GetValueOrDefault(device.Id));
        }
    }

    private void SyncSessionSelectionToDevice()
    {
        if (DevicesGrid.SelectedItem is not DeviceRow device)
            return;
        SessionsGrid.SelectedItem = _sessions.FirstOrDefault(x => x.DeviceId == device.Id);
    }

    private void RestoreSessionSelection(Guid? previousSessionId)
    {
        if (ReferenceEquals(MainTabs.SelectedItem, DevicesTab) && DevicesGrid.SelectedItem is DeviceRow)
        {
            SyncSessionSelectionToDevice();
            return;
        }

        if (previousSessionId is { } id)
            SessionsGrid.SelectedItem = _sessions.FirstOrDefault(x => x.SessionId == id);
    }

    private void SetConnectionState(bool connected, string? detail = null)
    {
        ServerStatusText.Text = connected ? "متصل" : "انقطع الاتصال";
        ServerAddressText.Text = _session?.ServerUrl ?? string.Empty;
        ConnectionDot.Fill = (Brush)FindResource(connected ? "SuccessBrush" : "DangerBrush");
        ConnectionErrorBanner.Visibility = connected ? Visibility.Collapsed : Visibility.Visible;
        if (!connected)
        {
            ConnectionErrorText.Text = string.IsNullOrWhiteSpace(detail)
                ? DefaultConnectionError
                : $"{detail} يتم عرض آخر بيانات تم تحميلها.";
        }
    }

    private void ShowToast(string text, string kind)
    {
        _pendingToastKind = kind;
        if (DashboardMessageText.Text == text)
            PresentToast();
        else
            DashboardMessageText.Text = text;
    }

    private void ShowError(Exception exception) =>
        ShowToast(SafeMessage(exception), exception is InvalidOperationException ? "Warning" : "Error");

    private void PresentToast()
    {
        var text = DashboardMessageText.Text;
        if (string.IsNullOrWhiteSpace(text))
        {
            _pendingToastKind = null;
            HideToast();
            return;
        }

        var kind = _pendingToastKind ?? ClassifyToast(text);
        _pendingToastKind = null;
        ToastHost.Tag = kind;
        ToastHost.Visibility = Visibility.Visible;
        _toastTimer.Stop();
        _toastTimer.Interval = TimeSpan.FromSeconds(kind == "Error" ? 10 : 6);
        _toastTimer.Start();
    }

    private void HideToast()
    {
        _toastTimer.Stop();
        ToastHost.Visibility = Visibility.Collapsed;
    }

    private static string ClassifyToast(string text)
    {
        var value = text.TrimStart();
        if (value.StartsWith("تم", StringComparison.Ordinal))
            return "Success";
        foreach (var prefix in new[]
                 {
                     "تعذر", "فشل", "لم يستجب", "انتهت", "مش قادر", "الخادم", "حصل خطأ", "انقطع"
                 })
        {
            if (value.StartsWith(prefix, StringComparison.Ordinal))
                return "Error";
        }

        foreach (var prefix in new[]
                 {
                     "اختر", "اختار", "اكتب", "أدخل", "حدد", "اعرض", "حمّل", "افتح", "أنهِ", "يجب",
                     "يمكن", "لازم", "ظبّط", "المبلغ", "الوقت", "الجهاز", "الجلسة", "الفاتورة", "الحساب",
                     "البيانات", "العملية", "الحاجة", "فيه", "مفيش", "حجم", "حزمة", "معاملات", "رد الخادم"
                 })
        {
            if (value.StartsWith(prefix, StringComparison.Ordinal))
                return "Warning";
        }

        return "Info";
    }

    private void ShowLogin()
    {
        LoginView.Visibility = Visibility.Visible;
        SetupView.Visibility = Visibility.Collapsed;
        DashboardView.Visibility = Visibility.Collapsed;
        LoginErrorText.Text = string.Empty;
        LoginErrorText.ClearValue(TextBlock.ForegroundProperty);
        SignedInText.Text = string.Empty;
    }

    private void SetBusy(bool busy)
    {
        _busy = busy;
        LoginButton.IsEnabled = !busy;
        CreateOwnerButton.IsEnabled = !busy;
        SavePricingButton.IsEnabled = !busy;
        BusyIndicator.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
        UpdateInvoiceActions();
    }

    private static long ToMinorUnits(decimal amount)
    {
        if (amount < 0 || amount > long.MaxValue / 100m)
            throw new ArgumentOutOfRangeException(nameof(amount), "المبلغ خارج النطاق المسموح. راجع الرقم.");

        return checked((long)decimal.Round(amount * 100m, 0, MidpointRounding.AwayFromZero));
    }

    // Cashiers on Arabic keyboards type Arabic-Indic digits and the Arabic decimal mark. Fold them to
    // the digits and separators of the current culture so the same amount parses however it was typed.
    private static string NormalizeDigits(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
            return string.Empty;

        var number = CultureInfo.CurrentCulture.NumberFormat;
        var builder = new System.Text.StringBuilder(text.Length);
        foreach (var ch in text.Trim())
        {
            builder.Append(ch switch
            {
                >= '\u0660' and <= '\u0669' => (char)('0' + (ch - '\u0660')),
                >= '\u06F0' and <= '\u06F9' => (char)('0' + (ch - '\u06F0')),
                '\u066B' => number.NumberDecimalSeparator.Length == 1 ? number.NumberDecimalSeparator[0] : '.',
                '\u066C' => number.NumberGroupSeparator.Length == 1 ? number.NumberGroupSeparator[0] : ',',
                '\u200F' or '\u200E' or '\u061C' => '\0',
                _ => ch
            });
        }

        return builder.ToString().Replace("\0", string.Empty, StringComparison.Ordinal);
    }

    private static bool TryParseAmount(string? text, out decimal value) =>
        decimal.TryParse(NormalizeDigits(text), NumberStyles.Number, CultureInfo.CurrentCulture, out value);

    private static bool TryParseWhole(string? text, out int value) =>
        int.TryParse(NormalizeDigits(text), NumberStyles.Integer, CultureInfo.InvariantCulture, out value);

    private static string FromMinorUnits(long amountMinor) =>
        (amountMinor / 100m).ToString("0.00", CultureInfo.CurrentCulture);

    // Every failure reaches the operator as one short Arabic sentence. The technical detail
    // (HTTP status, Server code, English exception text) goes to ManagerLog, never to the screen.
    private static string SafeMessage(Exception exception) => ArabicErrors.Describe(exception);
}

public sealed class SessionExpiryAlertRow : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    public SessionExpiryAlertRow(CyberSessionSummary session, DateTimeOffset alertedAt, string? alertedAtText = null)
    {
        SessionId = session.SessionId;
        DeviceId = session.DeviceId;
        DeviceName = session.DeviceName;
        CustomerName = string.IsNullOrWhiteSpace(session.CustomerName) ? "زبون عادي" : session.CustomerName;
        AlertedAtText = alertedAtText ?? alertedAt.ToLocalTime().ToString("g");
        Message = "الجلسة تقترب من نهاية وقتها المحدد.";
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
        RemainingText = $"{(long)remaining.TotalMinutes:00}:{remaining.Seconds:00}";
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(RemainingText)));
    }
}

public sealed class DeviceRow : INotifyPropertyChanged
{
    private bool _hasExpiryAlert;
    private string _expiryAlertText = "—";
    private CyberSessionSummary? _session;
    private DateTimeOffset _sessionCapturedAt = DateTimeOffset.UtcNow;

    public event PropertyChangedEventHandler? PropertyChanged;

    private void Raise(params string[] names)
    {
        foreach (var name in names)
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    public void SetExpiryAlert(SessionExpiryAlertRow? alert)
    {
        var hasAlert = alert is not null;
        var text = alert is null ? "—" : $"⚠ متبقي {alert.RemainingText}";
        if (_hasExpiryAlert == hasAlert && _expiryAlertText == text)
            return;

        _hasExpiryAlert = hasAlert;
        _expiryAlertText = text;
        Raise(nameof(HasExpiryAlert), nameof(ExpiryAlertText));
    }

    /// <summary>Presentation only: attaches the open session (if any) so the card can show its countdown.</summary>
    public void SetSession(CyberSessionSummary? session)
    {
        _session = session;
        _sessionCapturedAt = DateTimeOffset.UtcNow;
        Raise(nameof(HasSession), nameof(HeroText), nameof(HeroCaption), nameof(CustomerText),
            nameof(CustomerDetailText), nameof(SessionStatusLabel), nameof(CanStartSession),
            nameof(CanPause), nameof(CanResume));
    }

    /// <summary>Called once per second by the UI clock so the countdown moves between server refreshes.</summary>
    public void Tick()
    {
        if (_session is { Status: "Running" })
            Raise(nameof(HeroText));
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
                ? $"متعثر • {stalled.ToLocalTime():g}"
                : device.SessionCleanupPendingSinceUtc is { } pending
                    ? $"جارٍ التنظيف منذ {pending.ToLocalTime():g}"
                    : "جارٍ تنظيف البيانات";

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
        LastSeenText = device.LastSeenAtUtc?.ToLocalTime().ToString("g") ?? "لم يظهر بعد";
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

    // ---- presentation-only projections of the state above ----
    public string StateKey => Status switch
    {
        "Online" => "Available",
        "Busy" => "InUse",
        "Offline" => "Offline",
        "Maintenance" => "Maintenance",
        "Cleanup stalled" => "Error",
        "Cleaning data" => "Cleaning",
        _ => "Pending"
    };

    public string StateLabel => Status switch
    {
        "Cleanup stalled" => "تعذر تنظيف الجهاز",
        "Cleaning data" => "جارٍ تنظيف البيانات",
        _ => ArabicLabels.Translate(Status)
    };

    public bool HasSession => _session is not null;

    private double ElapsedMilliseconds =>
        _session is { Status: "Running" }
            ? Math.Max(0, (DateTimeOffset.UtcNow - _sessionCapturedAt).TotalMilliseconds)
            : 0;

    private static string FormatClock(double milliseconds)
    {
        var time = TimeSpan.FromMilliseconds(Math.Max(0, milliseconds));
        return time.TotalHours >= 1
            ? $"{(long)time.TotalHours:00}:{time.Minutes:00}:{time.Seconds:00}"
            : $"{time.Minutes:00}:{time.Seconds:00}";
    }

    public string HeroText
    {
        get
        {
            if (_session is { } session)
            {
                return session.RemainingMilliseconds is { } remaining
                    ? FormatClock(remaining - ElapsedMilliseconds)
                    : FormatClock(session.ActiveMilliseconds + ElapsedMilliseconds);
            }

            return StateKey switch
            {
                "Available" => "جاهز للاستخدام",
                "InUse" => "قيد الاستخدام",
                "Offline" => "غير متصل",
                "Maintenance" => "تحت الصيانة",
                "Error" => "تعذر تنظيف الجهاز",
                "Cleaning" => "جارٍ تنظيف البيانات",
                _ => "بانتظار الموافقة"
            };
        }
    }

    public string HeroCaption =>
        _session is not { } session
            ? "حالة الجهاز"
            : session.Status == "Paused"
                ? "الجلسة متوقفة مؤقتاً"
                : session.RemainingMilliseconds is null
                    ? "وقت اللعب (جلسة مفتوحة)"
                    : "الوقت المتبقي";

    private string SessionCustomerName =>
        _session is null
            ? "—"
            : string.IsNullOrWhiteSpace(_session.CustomerName) ? "زبون عادي" : _session.CustomerName;

    public string CustomerText => $"العميل: {SessionCustomerName}";
    public string CustomerDetailText => SessionCustomerName;
    public string SessionStatusLabel => _session is null ? "لا توجد جلسة" : ArabicLabels.Translate(_session.Status);
    public bool CanStartSession => Status == "Online" && _session is null;
    public bool CanPause => _session is { Status: "Running" };
    public bool CanResume => _session is { Status: "Paused" };
    public bool CanPowerCommand => Status == "Online";
    public bool CanToggleMaintenance => Status is not ("Busy" or "PendingApproval");
    public string MaintenanceActionText => Status == "Maintenance" ? "إخراج من الصيانة" : "وضع في الصيانة";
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
    public CyberAuditRow(CyberAuditEntry entry, string targetText)
    {
        Id = entry.Id;
        ActorDisplayName = entry.ActorDisplayName;
        ActionLabel = AuditPresenter.ActionLabel(entry.Action);
        TargetText = targetText;
        DetailsText = AuditPresenter.Details(entry.Action, entry.DetailsJson);
        OccurredText = entry.OccurredAtUtc.ToLocalTime().ToString("g");
    }

    public Guid Id { get; }
    public string ActorDisplayName { get; }
    public string ActionLabel { get; }
    public string TargetText { get; }
    public string DetailsText { get; }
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
        DeviceId = session.DeviceId;
        DeviceName = session.DeviceName;
        CustomerName = string.IsNullOrWhiteSpace(session.CustomerName) ? "زبون عادي" : session.CustomerName;
        Status = session.Status;
        var active = TimeSpan.FromMilliseconds(Math.Max(0, session.ActiveMilliseconds));
        ActiveTimeText = $"{(long)active.TotalHours:00}:{active.Minutes:00}:{active.Seconds:00}";
        ChargeText = $"{(session.EstimatedPlayChargeMinor / 100m).ToString("N2", CultureInfo.CurrentCulture)} ج.م";
        StartedText = session.StartedAtUtc.ToLocalTime().ToString("g");
    }

    public Guid SessionId { get; }
    public Guid DeviceId { get; }
    public string DeviceName { get; }
    public string CustomerName { get; }
    public string Status { get; }
    public string ActiveTimeText { get; }
    public string ChargeText { get; }
    public string StartedText { get; }
}
