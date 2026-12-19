using System.Diagnostics;
using System.IO.Compression;
using System.Net.Http.Json;
using System.Net.Http.Headers;
using System.Reflection;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Security.Principal;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace GameDesk.Cyber.Setup;

internal static class Program
{
    private const string ProductName = "GameDesk Cyber";
    private const string InstallRoot = @"C:\Program Files\GameDesk Cyber";
    private const string ServerService = "GameDeskCyberServer";
    private const string AgentService = "GameDeskCyberAgent";
    private const string WatchdogTask = "GameDeskCyberLauncherWatchdog";
    private const string FirewallRule = "GameDesk Cyber HTTPS 5180";

    [STAThread]
    private static void Main(string[] args)
    {
        ApplicationConfiguration.Initialize();
        try
        {
            if (!IsAdministrator())
            {
                var start = new ProcessStartInfo(Environment.ProcessPath!)
                {
                    UseShellExecute = true,
                    Verb = "runas",
                    Arguments = string.Join(" ", args.Select(Quote))
                };
                Process.Start(start);
                return;
            }

            if (args.Contains("--uninstall", StringComparer.OrdinalIgnoreCase))
            {
                Uninstall();
                return;
            }

            using var form = new SetupForm();
            if (form.ShowDialog() != DialogResult.OK) return;
            Install(form.ServerHost, form.PairingCode, form.DeviceName, form.Port, form.OwnerUserName, form.OwnerDisplayName, form.OwnerPassword);
            MessageBox.Show("تم تثبيت GameDesk Cyber. افتح Manager لإكمال إعداد حساب المحل والتحقق من اتصال الجهاز.",
                ProductName, MessageBoxButtons.OK, MessageBoxIcon.Information);
            Process.Start(new ProcessStartInfo(Path.Combine(InstallRoot, "Manager", "GameDesk.Cyber.Manager.exe")) { UseShellExecute = true });
        }
        catch (Exception ex)
        {
            MessageBox.Show("تعذر إكمال التثبيت:\n" + ex.Message, ProductName, MessageBoxButtons.OK, MessageBoxIcon.Error);
            Environment.ExitCode = 1;
        }
    }

    private static bool IsAdministrator()
    {
        using var identity = WindowsIdentity.GetCurrent();
        return new WindowsPrincipal(identity).IsInRole(WindowsBuiltInRole.Administrator);
    }

    private static void Install(string host, string pairingCode, string deviceName, int port, string ownerUserName, string ownerDisplayName, string ownerPassword)
    {
        if (string.IsNullOrWhiteSpace(host) || host.Length > 253 ||
            host.Any(c => !(char.IsAsciiLetterOrDigit(c) || c is '.' or '-')) ||
            host.StartsWith('.') || host.EndsWith('.'))
            throw new InvalidOperationException("اكتب اسم DNS صالح للسيرفر.");
        if (pairingCode.Length != 0 && (pairingCode.Length != 6 || pairingCode.Any(c => !char.IsAsciiDigit(c))))
            throw new InvalidOperationException("كود الربط يجب أن يكون فارغًا أو مكونًا من 6 أرقام.");
        if (string.IsNullOrWhiteSpace(deviceName) || deviceName.Length > 80)
            throw new InvalidOperationException("اسم الجهاز غير صالح.");
        if (string.IsNullOrWhiteSpace(ownerUserName) || ownerUserName.Length > 80 ||
            string.IsNullOrWhiteSpace(ownerDisplayName) || ownerDisplayName.Length > 100 ||
            ownerPassword.Length < 12)
            throw new InvalidOperationException("بيانات حساب المالك غير صالحة؛ كلمة المرور يجب ألا تقل عن 12 حرفًا.");

        var stage = Path.Combine(Path.GetTempPath(), "GameDeskCyberSetup-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(stage);
        try
        {
            using var payload = Assembly.GetExecutingAssembly().GetManifestResourceStream("GameDesk.Cyber.Setup.Payload.zip")
                ?? throw new InvalidOperationException("ملفات التثبيت المضمنة غير موجودة.");
            using (var archive = new ZipArchive(payload, ZipArchiveMode.Read))
                archive.ExtractToDirectory(stage);

            StopService(ServerService);
            StopService(AgentService);
            Directory.CreateDirectory(InstallRoot);
            var runningSetup = Environment.ProcessPath ?? throw new InvalidOperationException("مسار Setup.exe غير معروف.");
            var installedSetup = Path.Combine(InstallRoot, "GameDesk-Cyber-Setup.exe");
            if (!string.Equals(Path.GetFullPath(runningSetup), Path.GetFullPath(installedSetup), StringComparison.OrdinalIgnoreCase))
                File.Copy(runningSetup, installedSetup, true);
            CopyTree(Path.Combine(stage, "Server"), Path.Combine(InstallRoot, "Server"));
            CopyTree(Path.Combine(stage, "Agent"), Path.Combine(InstallRoot, "Agent"));
            CopyTree(Path.Combine(stage, "Manager"), Path.Combine(InstallRoot, "Manager"));
            CopyTree(Path.Combine(stage, "Launcher"), Path.Combine(InstallRoot, "Launcher"));

            var cert = EnsureServerCertificate(host);
            var programDataGameDesk = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "GameDesk", "Cyber");
            Directory.CreateDirectory(programDataGameDesk);
            var certPath = Path.Combine(InstallRoot, "GameDeskCyberServer.cer");
            File.WriteAllBytes(certPath, cert.Export(X509ContentType.Cert));
            TrustCertificate(cert);
            var keyPath = GetCngPrivateKeyPath(cert);
            CreateService(ServerService, "GameDesk Cyber Server",
                Path.Combine(InstallRoot, "Server", "GameDesk.Cyber.Server.exe"), "NT AUTHORITY\\LocalService", true);
            SetServiceEnvironment(ServerService, new[]
            {
                "GameDesk__Cyber__Network__Mode=Lan",
                $"GameDesk__Cyber__Network__Port={port}",
                $"GameDesk__Cyber__Tls__CertificateThumbprint={cert.Thumbprint}",
                $"GameDesk__Cyber__BootstrapSecret={Convert.ToBase64String(RandomNumberGenerator.GetBytes(48))}",
                $"AllowedHosts={host};{Environment.MachineName};localhost;127.0.0.1"
            });
            Run("icacls.exe", $"\"{Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "GameDesk")}\" /inheritance:r /grant:r *S-1-5-18:(OI)(CI)F *S-1-5-32-544:(OI)(CI)F *S-1-5-19:(OI)(CI)M \"NT SERVICE\\{ServerService}:(OI)(CI)M\" /T /C");
            Run("icacls.exe", $"\"{keyPath}\" /grant *S-1-5-19:R \"NT SERVICE\\{ServerService}:R\"");
            CreateFirewallRule(port);
            CreateService(AgentService, "GameDesk Cyber PC Agent",
                Path.Combine(InstallRoot, "Agent", "GameDesk.Cyber.Agent.exe"), "LocalSystem", false);
            Run("icacls.exe", $"\"{Path.Combine(InstallRoot, "Agent", "appsettings.json")}\" /inheritance:r /grant:r SYSTEM:R BUILTIN\\Administrators:F");
            Run("icacls.exe", $"\"{Path.Combine(InstallRoot, "Launcher")}\" /inheritance:r /grant:r *S-1-5-18:(OI)(CI)F *S-1-5-32-544:(OI)(CI)F *S-1-5-32-545:(OI)(CI)RX /T /C");
            CreateManagerShortcut();
            RegisterLauncherWatchdog();
            RegisterUninstaller(cert.Thumbprint);
            StartService(ServerService);
            var invitationCode = WaitForServerReadyAndBootstrap(host, port, cert.Thumbprint, ownerUserName, ownerDisplayName, ownerPassword);
            ConfigureAgent(string.IsNullOrWhiteSpace(pairingCode) ? invitationCode : pairingCode, deviceName, host, port);
            StartService(AgentService);
            cert.Dispose();
        }
        finally
        {
            try { Directory.Delete(stage, true); } catch { }
        }
    }

    private static string WaitForServerReadyAndBootstrap(string host, int port, string thumbprint, string ownerUserName, string ownerDisplayName, string ownerPassword)
    {
        using var handler = new HttpClientHandler
        {
            ServerCertificateCustomValidationCallback = (_, certificate, _, _) =>
                certificate is not null && string.Equals(certificate.GetCertHashString(), thumbprint, StringComparison.OrdinalIgnoreCase)
        };
        using var client = new HttpClient(handler)
        {
            BaseAddress = new Uri($"https://{host}:{port}/"),
            Timeout = TimeSpan.FromSeconds(3)
        };
        WaitUntilReady(client);

        using var key = Microsoft.Win32.Registry.LocalMachine.OpenSubKey($@"SYSTEM\CurrentControlSet\Services\{ServerService}");
        var values = key?.GetValue("Environment") as string[] ?? [];
        var prefix = "GameDesk__Cyber__BootstrapSecret=";
        var entry = values.FirstOrDefault(value => value.StartsWith(prefix, StringComparison.Ordinal));
        var secret = entry is null ? throw new InvalidOperationException("مفتاح إعداد المالك الأول غير موجود.") : entry[prefix.Length..];
        var request = new { bootstrapSecret = secret, userName = ownerUserName, displayName = ownerDisplayName, password = ownerPassword };
        using var response = client.PostAsJsonAsync("api/v1/auth/bootstrap", request).GetAwaiter().GetResult();
        if (response.StatusCode != System.Net.HttpStatusCode.Conflict && !response.IsSuccessStatusCode)
            throw new InvalidOperationException("تعذر إنشاء حساب المالك الأول. استجابة السيرفر: " + (int)response.StatusCode);

        // The one-time bootstrap secret must not remain in the Service Control Manager registry or process environment.
        using (var writableKey = Microsoft.Win32.Registry.LocalMachine.OpenSubKey($@"SYSTEM\CurrentControlSet\Services\{ServerService}", true))
        {
            var current = writableKey?.GetValue("Environment") as string[] ?? [];
            var prefixToRemove = "GameDesk__Cyber__BootstrapSecret=";
            writableKey?.SetValue("Environment", current.Where(value => !value.StartsWith(prefixToRemove, StringComparison.Ordinal)).ToArray(), Microsoft.Win32.RegistryValueKind.MultiString);
        }
        StopService(ServerService);
        StartService(ServerService);
        WaitUntilReady(client);

        using var login = client.PostAsJsonAsync("api/v1/auth/login", new { userName = ownerUserName, password = ownerPassword }).GetAwaiter().GetResult();
        if (!login.IsSuccessStatusCode)
            throw new InvalidOperationException("تعذر تسجيل الدخول بحساب المالك لإنشاء دعوة ربط الجهاز.");
        using var loginJson = JsonDocument.Parse(login.Content.ReadAsStringAsync().GetAwaiter().GetResult());
        var accessToken = loginJson.RootElement.GetProperty("accessToken").GetString();
        if (string.IsNullOrWhiteSpace(accessToken))
            throw new InvalidOperationException("السيرفر لم يرجع رمز دخول صالحًا لحساب المالك.");
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", accessToken);
        using var invitation = client.PostAsync("api/v1/devices/pairing-invitations", null).GetAwaiter().GetResult();
        if (!invitation.IsSuccessStatusCode)
            throw new InvalidOperationException("تعذر إنشاء دعوة ربط تلقائية للجهاز.");
        using var invitationJson = JsonDocument.Parse(invitation.Content.ReadAsStringAsync().GetAwaiter().GetResult());
        var code = invitationJson.RootElement.GetProperty("code").GetString();
        return string.IsNullOrWhiteSpace(code) ? throw new InvalidOperationException("السيرفر لم يرجع كود ربط صالحًا.") : code;
    }

    private static void WaitUntilReady(HttpClient client)
    {
        for (var attempt = 0; attempt < 45; attempt++)
        {
            try
            {
                using var response = client.GetAsync("health/ready").GetAwaiter().GetResult();
                if (response.IsSuccessStatusCode) return;
            }
            catch (HttpRequestException) { }
            catch (TaskCanceledException) { }
            Thread.Sleep(1000);
        }
        throw new InvalidOperationException("خدمة السيرفر لم تصل إلى حالة Ready خلال 45 ثانية.");
    }

    private static X509Certificate2 EnsureServerCertificate(string dnsName)
    {
        using var store = new X509Store(StoreName.My, StoreLocation.LocalMachine);
        store.Open(OpenFlags.ReadWrite);
        var existing = store.Certificates.Cast<X509Certificate2>().FirstOrDefault(c =>
            c.FriendlyName == "GameDesk Cyber LAN TLS" && c.HasPrivateKey &&
            c.NotAfter > DateTime.Now &&
            c.GetNameInfo(X509NameType.DnsName, false).Equals(dnsName, StringComparison.OrdinalIgnoreCase));
        if (existing is not null) return existing;

        var keyParameters = new CngKeyCreationParameters
        {
            Provider = CngProvider.MicrosoftSoftwareKeyStorageProvider,
            KeyCreationOptions = CngKeyCreationOptions.MachineKey,
            ExportPolicy = CngExportPolicies.None,
            KeyUsage = CngKeyUsages.AllUsages
        };
        using var cngKey = CngKey.Create(CngAlgorithm.Rsa, null, keyParameters);
        using var rsa = new RSACng(cngKey);
        var request = new CertificateRequest($"CN={dnsName}", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        var san = new SubjectAlternativeNameBuilder();
        san.AddDnsName(dnsName);
        san.AddDnsName(Environment.MachineName);
        san.AddDnsName("localhost");
        request.CertificateExtensions.Add(san.Build());
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            new OidCollection { new("1.3.6.1.5.5.7.3.1") }, false));
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature | X509KeyUsageFlags.KeyEncipherment, true));
        using var generated = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-5), DateTimeOffset.UtcNow.AddYears(3));
        generated.FriendlyName = "GameDesk Cyber LAN TLS";
        store.Add(generated);
        return new X509Certificate2(generated);
    }

    private static string GetCngPrivateKeyPath(X509Certificate2 certificate)
    {
        using var key = certificate.GetRSAPrivateKey() as System.Security.Cryptography.RSACng
            ?? throw new InvalidOperationException("مخزن مفاتيح الشهادة غير مدعوم على هذا الجهاز.");
        var path = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
            "Microsoft", "Crypto", "Keys", key.Key.UniqueName);
        if (!File.Exists(path)) throw new FileNotFoundException("ملف المفتاح الخاص بالشهادة غير موجود.", path);
        return path;
    }

    private static void TrustCertificate(X509Certificate2 certificate)
    {
        using var root = new X509Store(StoreName.Root, StoreLocation.LocalMachine);
        root.Open(OpenFlags.ReadWrite);
        if (!root.Certificates.Cast<X509Certificate2>().Any(c => c.Thumbprint == certificate.Thumbprint))
            root.Add(new X509Certificate2(certificate.RawData));
    }

    private static void ConfigureAgent(string code, string name, string host, int port)
    {
        var path = Path.Combine(InstallRoot, "Agent", "appsettings.json");
        using var document = JsonDocument.Parse(File.ReadAllText(path));
        var root = JsonNode.Parse(document.RootElement.GetRawText())!;
        var section = root["GameDeskCyber"]!;
        section["ServerUrl"] = $"https://{host}:{port}";
        section["PairingCode"] = code;
        section["DisplayName"] = name;
        File.WriteAllText(path, root.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
    }

    private static void CreateService(string name, string display, string executable, string account, bool serviceSid)
    {
        if (!File.Exists(executable)) throw new FileNotFoundException("ملفات أحد المكونات غير موجودة.", executable);
        var exists = Run("sc.exe", $"query {name}", false);
        if (exists.ExitCode == 0) Run("sc.exe", $"config {name} binPath= \"{executable}\" DisplayName= \"{display}\" start= delayed-auto obj= \"{account}\"");
        else Run("sc.exe", $"create {name} binPath= \"{executable}\" DisplayName= \"{display}\" start= delayed-auto obj= \"{account}\"");
        Run("sc.exe", $"description {name} \"{display}\"");
        Run("sc.exe", $"failure {name} reset= 86400 actions= restart/5000/restart/30000/restart/60000");
        Run("sc.exe", $"failureflag {name} 1");
        if (serviceSid) Run("sc.exe", $"sidtype {name} unrestricted");
    }

    private static void SetServiceEnvironment(string service, string[] values)
    {
        using var key = Microsoft.Win32.Registry.LocalMachine.CreateSubKey($@"SYSTEM\CurrentControlSet\Services\{service}", true);
        key!.SetValue("Environment", values, Microsoft.Win32.RegistryValueKind.MultiString);
    }

    private static void CreateFirewallRule(int port)
    {
        Run("netsh.exe", $"advfirewall firewall delete rule name=\"{FirewallRule}\"", false);
        Run("netsh.exe", $"advfirewall firewall add rule name=\"{FirewallRule}\" dir=in action=allow protocol=TCP localport={port} remoteip=localsubnet profile=domain,private");
    }

    private static void CreateManagerShortcut()
    {
        var shortcut = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonPrograms), "GameDesk Cyber Manager.lnk");
        Directory.CreateDirectory(Path.GetDirectoryName(shortcut)!);
        var script = Type.GetTypeFromProgID("WScript.Shell")!;
        dynamic shell = Activator.CreateInstance(script)!;
        dynamic link = shell.CreateShortcut(shortcut);
        link.TargetPath = Path.Combine(InstallRoot, "Manager", "GameDesk.Cyber.Manager.exe");
        link.WorkingDirectory = Path.Combine(InstallRoot, "Manager");
        link.Description = "GameDesk Cyber shop Manager";
        link.Save();
    }

    private static void RegisterLauncherWatchdog()
    {
        var startup = Environment.GetFolderPath(Environment.SpecialFolder.CommonStartup);
        Directory.CreateDirectory(startup);
        var script = Type.GetTypeFromProgID("WScript.Shell")!;
        dynamic shell = Activator.CreateInstance(script)!;
        dynamic link = shell.CreateShortcut(Path.Combine(startup, "GameDesk Cyber Launcher Watchdog.lnk"));
        link.TargetPath = Path.Combine(InstallRoot, "Launcher", "GameDesk.Cyber.Launcher.exe");
        link.Arguments = "--watchdog";
        link.WorkingDirectory = Path.Combine(InstallRoot, "Launcher");
        link.Description = "GameDesk Cyber customer Launcher watchdog";
        link.Save();
    }

    private static void RegisterUninstaller(string thumbprint)
    {
        using var key = Microsoft.Win32.Registry.LocalMachine.CreateSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\GameDeskCyber", true);
        key!.SetValue("DisplayName", ProductName);
        key.SetValue("DisplayVersion", "1.0.0");
        key.SetValue("Publisher", "GameDesk");
        key.SetValue("InstallLocation", InstallRoot);
        key.SetValue("CertificateThumbprint", thumbprint);
        key.SetValue("UninstallString", $"\"{Path.Combine(InstallRoot, "GameDesk-Cyber-Setup.exe")}\" --uninstall");
        key.SetValue("NoModify", 1, Microsoft.Win32.RegistryValueKind.DWord);
        key.SetValue("NoRepair", 1, Microsoft.Win32.RegistryValueKind.DWord);
    }

    private static void Uninstall()
    {
        StopService(AgentService);
        StopService(ServerService);
        var uninstallKey = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\GameDeskCyber");
        var thumbprint = uninstallKey?.GetValue("CertificateThumbprint") as string;
        uninstallKey?.Close();
        if (!string.IsNullOrWhiteSpace(thumbprint))
        {
            RemoveCertificate(StoreName.Root, thumbprint);
            RemoveCertificate(StoreName.My, thumbprint);
        }
        Run("sc.exe", $"delete {AgentService}", false);
        Run("sc.exe", $"delete {ServerService}", false);
        Run("netsh.exe", $"advfirewall firewall delete rule name=\"{FirewallRule}\"", false);
        Run("schtasks.exe", $"/Delete /TN \"{WatchdogTask}\" /F", false);
        var startup = Environment.GetFolderPath(Environment.SpecialFolder.CommonStartup);
        TryDelete(Path.Combine(startup, "GameDesk Cyber Launcher Watchdog.lnk"));
        var shortcut = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonPrograms), "GameDesk Cyber Manager.lnk");
        TryDelete(shortcut);
        Microsoft.Win32.Registry.LocalMachine.DeleteSubKeyTree(@"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\GameDeskCyber", false);
        if (Directory.Exists(InstallRoot))
        {
            var cleanup = new ProcessStartInfo("cmd.exe")
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                Arguments = $"/c timeout /t 2 /nobreak > nul & rmdir /s /q \"{InstallRoot}\""
            };
            Process.Start(cleanup);
        }
        MessageBox.Show("تمت إزالة الخدمات وقواعد الفايروول والشهادات. سيكتمل حذف ملفات البرنامج بعد إغلاق المثبت. بيانات المحل والنسخ الاحتياطية في ProgramData لم يتم حذفها.", ProductName);
    }

    private static void RemoveCertificate(StoreName storeName, string thumbprint)
    {
        using var store = new X509Store(storeName, StoreLocation.LocalMachine);
        store.Open(OpenFlags.ReadWrite);
        foreach (var certificate in store.Certificates.Cast<X509Certificate2>().Where(c => c.Thumbprint == thumbprint).ToArray())
            store.Remove(certificate);
    }

    private static void StopService(string name)
    {
        Run("sc.exe", $"stop {name}", false);
        Thread.Sleep(1200);
    }

    private static void StartService(string name) => Run("sc.exe", $"start {name}");
    private static void TryDelete(string path) { try { if (File.Exists(path)) File.Delete(path); } catch { } }

    private static void CopyTree(string source, string destination)
    {
        if (!Directory.Exists(source)) throw new DirectoryNotFoundException("حزمة المكونات غير مكتملة: " + source);
        Directory.CreateDirectory(destination);
        foreach (var file in Directory.EnumerateFiles(source, "*", SearchOption.AllDirectories))
        {
            var target = Path.Combine(destination, Path.GetRelativePath(source, file));
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.Copy(file, target, true);
        }
    }

    private static (int ExitCode, string Output) Run(string file, string arguments, bool required = true)
    {
        using var process = Process.Start(new ProcessStartInfo(file, arguments)
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        })!;
        var output = process.StandardOutput.ReadToEnd() + process.StandardError.ReadToEnd();
        process.WaitForExit();
        if (required && process.ExitCode != 0)
            throw new InvalidOperationException($"{Path.GetFileName(file)} فشل ({process.ExitCode}): {output}");
        return (process.ExitCode, output);
    }

    private static string Quote(string value) => "\"" + value.Replace("\"", "\\\"") + "\"";
}

internal sealed class SetupForm : Form
{
    private readonly TextBox host = new() { Text = Environment.MachineName, Width = 260 };
    private readonly TextBox code = new() { MaxLength = 6, Width = 100 };
    private readonly TextBox device = new() { Text = Environment.MachineName, Width = 260 };
    private readonly TextBox ownerUser = new() { Text = "owner", Width = 260 };
    private readonly TextBox ownerDisplay = new() { Text = "Shop Owner", Width = 260 };
    private readonly TextBox ownerPassword = new() { Width = 260, UseSystemPasswordChar = true };
    private readonly NumericUpDown port = new() { Minimum = 1024, Maximum = 65535, Value = 5180, Width = 100 };

    public string ServerHost => host.Text.Trim();
    public string PairingCode => code.Text.Trim();
    public string DeviceName => device.Text.Trim();
    public string OwnerUserName => ownerUser.Text.Trim();
    public string OwnerDisplayName => ownerDisplay.Text.Trim();
    public string OwnerPassword => ownerPassword.Text;
    public int Port => (int)port.Value;

    public SetupForm()
    {
        Text = "تثبيت GameDesk Cyber";
        Width = 470;
        Height = 440;
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        MinimizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        var layout = new TableLayoutPanel { Dock = DockStyle.Fill, Padding = new Padding(18), ColumnCount = 2, RowCount = 9 };
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 135));
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        AddRow(layout, 0, "اسم سيرفر المحل:", host);
        AddRow(layout, 1, "منفذ HTTPS:", port);
        AddRow(layout, 2, "كود ربط الجهاز:", code);
        AddRow(layout, 3, "اسم الجهاز:", device);
        AddRow(layout, 4, "اسم دخول المالك:", ownerUser);
        AddRow(layout, 5, "اسم المالك:", ownerDisplay);
        AddRow(layout, 6, "كلمة مرور المالك:", ownerPassword);
        var note = new Label { Text = "اترك كود الربط فارغًا للتثبيت الأول؛ سيتم إنشاء حساب المالك ودعوة ربط الجهاز تلقائيًا. أدخل كودًا فقط عند ربط الجهاز بسيرفر موجود بالفعل.", AutoSize = true, MaximumSize = new Size(390, 65) };
        layout.Controls.Add(note, 0, 7); layout.SetColumnSpan(note, 2);
        var buttons = new FlowLayoutPanel { FlowDirection = FlowDirection.RightToLeft, Dock = DockStyle.Fill };
        var install = new Button { Text = "تثبيت", DialogResult = DialogResult.OK, AutoSize = true };
        var cancel = new Button { Text = "إلغاء", DialogResult = DialogResult.Cancel, AutoSize = true };
        buttons.Controls.Add(install); buttons.Controls.Add(cancel);
        layout.Controls.Add(buttons, 0, 8); layout.SetColumnSpan(buttons, 2);
        Controls.Add(layout);
        AcceptButton = install;
        CancelButton = cancel;
    }

    private static void AddRow(TableLayoutPanel panel, int row, string label, Control control)
    {
        panel.RowStyles.Add(new RowStyle(SizeType.Absolute, 38));
        panel.Controls.Add(new Label { Text = label, AutoSize = true, Anchor = AnchorStyles.Left }, 0, row);
        control.Anchor = AnchorStyles.Left;
        panel.Controls.Add(control, 1, row);
    }
}