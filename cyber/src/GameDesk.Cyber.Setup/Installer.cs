using System.Diagnostics;
using System.IO.Compression;
using System.Net;
using System.Net.Http.Json;
using System.Net.NetworkInformation;
using System.Reflection;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace GameDesk.Cyber.Setup;

/// <summary>
/// Runs the install as a sequence of named steps. Every step is logged before it starts, so a
/// failure always names the step that broke, and the log file holds the commands and their output.
/// </summary>
internal sealed class Installer
{
    private const string InstallRoot = @"C:\Program Files\GameDesk Cyber";
    private const string ServerService = "GameDeskCyberServer";
    private const string AgentService = "GameDeskCyberAgent";
    private const string ServerStartupTask = "GameDeskCyberServerAtStartup";
    private const string AgentStartupTask = "GameDeskCyberAgentAtStartup";
    private const string StartupPathsFileName = "startup-paths.json";
    private const string DatabaseFileName = "gamedesk-cyber.db";
    private const string WatchdogTask = "GameDeskCyberLauncherWatchdog";
    private const string FirewallRule = "GameDesk Cyber HTTPS 5180";
    private const string CertificateFriendlyName = "GameDesk Cyber LAN TLS";
    private const string PayloadResource = "GameDesk.Cyber.Setup.Payload.zip";

    private readonly SetupLog log;
    private string stageDirectory = string.Empty;
    private string[] serverEnvironment = Array.Empty<string>();
    private ComponentStartMode serverStartMode = ComponentStartMode.Service;
    private int port = 5180;

    public Installer(SetupLog log)
    {
        this.log = log;
    }

    public static string InstalledManagerPath => Path.Combine(InstallRoot, "Manager", "GameDesk.Cyber.Manager.exe");

    public InstallResult Install(InstallRequest request)
    {
        port = request.Port;
        stageDirectory = Path.Combine(Path.GetTempPath(), "GameDeskCyberSetup-" + Guid.NewGuid().ToString("N"));
        var completed = false;
        try
        {
            Step("التحقق من البيانات المدخلة", request.Validate);
            Step("فحص الجهاز قبل التثبيت", () => Preflight(request));
            Step("استخراج ملفات التثبيت", ExtractPayload);
            Step("إيقاف أي نسخة قديمة", StopExistingServices);
            Step("نسخ ملفات البرنامج", CopyProgramFiles);

            using var certificate = Step("إنشاء شهادة HTTPS للمحل", () => EnsureServerCertificate(request.Host));
            Step("تسجيل الشهادة على الجهاز", () => TrustCertificate(certificate));
            Step("تثبيت خدمة السيرفر", () => InstallServerService(request.Host, certificate));
            Step("فتح المنفذ في الفايروول", CreateFirewallRule);
            Step("تثبيت خدمة جهاز اللاعب", InstallAgentService);
            Step("إنشاء الاختصارات", () => CreateShortcuts(certificate.Thumbprint));
            Step("تجهيز قاعدة بيانات المحل", () => PrepareShopDatabase(request));
            Step("تشغيل السيرفر", () => StartServerForTheFirstTime(certificate.Thumbprint));
            var invitationCode = Step(
                "إنشاء حساب المالك وربط الجهاز",
                () => BootstrapOwnerAndPair(request, certificate.Thumbprint));
            Step("ضبط برنامج الجهاز", () => ConfigureAgent(request, invitationCode));
            Step("تشغيل خدمة الجهاز", StartAgentForTheFirstTime);

            completed = true;
            return new InstallResult(InstalledManagerPath, $"https://{request.Host}:{request.Port}/", invitationCode);
        }
        finally
        {
            if (completed)
            {
                TryDeleteDirectory(stageDirectory);
            }
            else
            {
                log.Warn("التثبيت ما كملش. الملفات المستخرجة اتسابت للمراجعة في: " + stageDirectory);
            }
        }
    }

    public void Uninstall(bool interactive)
    {
        Step("إيقاف خدمة الجهاز", () => StopComponent(AgentService, AgentStartupTask));
        Step("إيقاف خدمة السيرفر", () => StopComponent(ServerService, ServerStartupTask));
        Run("schtasks.exe", $"/Delete /TN \"{AgentStartupTask}\" /F", required: false);
        Run("schtasks.exe", $"/Delete /TN \"{ServerStartupTask}\" /F", required: false);
        StopLingeringProcess("GameDesk.Cyber.Agent");
        StopLingeringProcess("GameDesk.Cyber.Server");
        TryDelete(Path.Combine(ProgramDataDirectory, "GameDesk", "Cyber", StartupPathsFileName));
        var thumbprint = ReadUninstallThumbprint();
        if (!string.IsNullOrWhiteSpace(thumbprint))
        {
            Step("إزالة الشهادة", () =>
            {
                RemoveCertificate(StoreName.Root, thumbprint);
                RemoveCertificate(StoreName.My, thumbprint);
            });
        }

        Run("sc.exe", $"delete {AgentService}", required: false);
        Run("sc.exe", $"delete {ServerService}", required: false);
        Run("netsh.exe", $"advfirewall firewall delete rule name=\"{FirewallRule}\"", required: false);
        Run("schtasks.exe", $"/Delete /TN \"{WatchdogTask}\" /F", required: false);
        var startup = Environment.GetFolderPath(Environment.SpecialFolder.CommonStartup);
        TryDelete(Path.Combine(startup, "GameDesk Cyber Launcher Watchdog.lnk"));
        var shortcut = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonPrograms), "GameDesk Cyber Manager.lnk");
        TryDelete(shortcut);
        Microsoft.Win32.Registry.LocalMachine.DeleteSubKeyTree(
            @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\GameDeskCyber",
            throwOnMissingSubKey: false);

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

        if (interactive)
        {
            MessageBox.Show(
                "تمت إزالة الخدمات وقواعد الفايروول والشهادات. سيكتمل حذف ملفات البرنامج بعد إغلاق المثبت. بيانات المحل والنسخ الاحتياطية في ProgramData لم يتم حذفها.",
                "GameDesk Cyber");
        }
    }

    private void Preflight(InstallRequest request)
    {
        log.Info($"    المسار: {InstallRoot}، المنفذ: {port}، السيرفر: {request.Host}");

        var probe = Path.Combine(Path.GetTempPath(), "gdc-probe-" + Guid.NewGuid().ToString("N") + ".tmp");
        File.WriteAllText(probe, "ok");
        File.Delete(probe);
        log.Info("    مجلد الملفات المؤقتة قابل للكتابة.");

        long requiredBytes;
        using (var payload = OpenPayload())
        {
            using var archive = new ZipArchive(payload, ZipArchiveMode.Read);
            requiredBytes = archive.Entries.Sum(entry => entry.Length);
        }

        requiredBytes += new FileInfo(Environment.ProcessPath!).Length;
        requiredBytes += 200L * 1024 * 1024;

        var root = Path.GetPathRoot(InstallRoot) ?? @"C:\";
        var drive = new DriveInfo(root);
        var freeBytes = drive.AvailableFreeSpace;
        log.Info($"    مساحة فاضية على {root}: {freeBytes / 1048576} ميجا، والمطلوب {requiredBytes / 1048576} ميجا.");
        if (freeBytes < requiredBytes)
        {
            throw new InvalidOperationException(
                $"المساحة الفاضية على {root} مش كفاية. محتاج {requiredBytes / 1048576} ميجا وفيه {freeBytes / 1048576} ميجا.");
        }

        if (!IsAdministrator())
        {
            throw new InvalidOperationException("التثبيت لازم يتشغل بصلاحيات مسؤول.");
        }
    }

    private Stream OpenPayload()
    {
        var payload = Assembly.GetExecutingAssembly().GetManifestResourceStream(PayloadResource)
            ?? throw new InvalidOperationException(
                "ملفات التثبيت المضمنة مش موجودة جوه الملف ده. نزّل الحزمة تاني من نفس اللينك.");
        log.Info($"    حجم ملفات التثبيت المضمنة: {payload.Length / 1048576.0:F1} ميجا.");
        return payload;
    }

    private void ExtractPayload()
    {
        Directory.CreateDirectory(stageDirectory);
        using var payload = OpenPayload();
        try
        {
            using var archive = new ZipArchive(payload, ZipArchiveMode.Read);
            log.Info($"    عدد الملفات المضمنة: {archive.Entries.Count}.");
            archive.ExtractToDirectory(stageDirectory);
        }
        catch (InvalidDataException ex)
        {
            throw new InvalidOperationException(
                "ملفات التثبيت المضمنة تالفة (الملف المضغوط مش سليم). نزّل الحزمة تاني.", ex);
        }

        log.Info("    الاستخراج خلص: " + stageDirectory);
    }

    private void StopExistingServices()
    {
        StopComponent(ServerService, ServerStartupTask);
        StopComponent(AgentService, AgentStartupTask);

        // A stopped service is not a stopped process. The Agent can take a few seconds to exit and it
        // keeps the installed files open until it does, so copying over them fails with "Access to the
        // path ... is denied" and a reinstall dies at the copy step.
        WaitForProcessesToExit("GameDesk.Cyber.Agent", TimeSpan.FromSeconds(20));
        WaitForProcessesToExit("GameDesk.Cyber.Server", TimeSpan.FromSeconds(20));

        // The Manager and the kiosk Launcher are ordinary applications holding the same files.
        StopApplication("GameDesk.Cyber.Manager", "برنامج المدير");
        StopApplication("GameDesk.Cyber.Launcher", "برنامج الجهاز");

        var deadline = DateTime.UtcNow.AddSeconds(15);
        while (DateTime.UtcNow < deadline && IsPortListening(port))
        {
            Thread.Sleep(500);
        }

        if (IsPortListening(port))
        {
            // A server started by hand from the package folder (the usual way to test) holds the port.
            StopHandStartedServer();
            deadline = DateTime.UtcNow.AddSeconds(10);
            while (DateTime.UtcNow < deadline && IsPortListening(port))
            {
                Thread.Sleep(500);
            }
        }

        if (IsPortListening(port))
        {
            throw new InvalidOperationException(
                $"المنفذ {port} مستخدم بالفعل بواسطة برنامج تاني على الجهاز. اقفله، أو غيّر المنفذ في شاشة التثبيت.");
        }
    }

    private void WaitForProcessesToExit(string processName, TimeSpan budget)
    {
        var deadline = DateTime.UtcNow + budget;
        while (DateTime.UtcNow < deadline && Process.GetProcessesByName(processName).Length > 0)
        {
            Thread.Sleep(300);
        }

        if (Process.GetProcessesByName(processName).Length > 0)
        {
            log.Warn($"    {processName} لسه شغال بعد {budget.TotalSeconds:F0} ثانية.");
        }
    }

    private void StopApplication(string processName, string label)
    {
        foreach (var process in Process.GetProcessesByName(processName))
        {
            try
            {
                log.Info($"    إغلاق {label} (PID {process.Id}) عشان التثبيت يحدّث ملفاته.");
                process.Kill(entireProcessTree: true);
                process.WaitForExit(10000);
            }
            catch (Exception ex)
            {
                log.Warn($"    تعذر إغلاق {label} (PID {process.Id}): {ex.Message}");
            }
        }
    }

    private void StopHandStartedServer()
    {
        var packageDirectory = Path.GetDirectoryName(Environment.ProcessPath);
        var packageServerPath = string.IsNullOrWhiteSpace(packageDirectory)
            ? null
            : Path.GetFullPath(Path.Combine(packageDirectory, "Server", "GameDesk.Cyber.Server.exe"));

        foreach (var process in Process.GetProcessesByName("GameDesk.Cyber.Server"))
        {
            string? processPath;
            try
            {
                processPath = process.MainModule?.FileName;
            }
            catch (Exception ex)
            {
                log.Warn($"    تعذر معرفة مسار نسخة السيرفر PID {process.Id}: {ex.Message}");
                continue;
            }

            if (packageServerPath is null || string.IsNullOrWhiteSpace(processPath) ||
                !string.Equals(Path.GetFullPath(processPath), packageServerPath, StringComparison.OrdinalIgnoreCase))
            {
                log.Info($"    سايب نسخة السيرفر PID {process.Id} لأنها مش نسخة الحزمة جنب Setup.exe.");
                continue;
            }

            log.Warn($"    فيه نسخة السيرفر جنب Setup.exe شغالة بإيد من فولدر الحزمة (PID {process.Id})، هنقفلها عشان التثبيت ياخد المنفذ.");
            try
            {
                process.Kill(entireProcessTree: true);
                process.WaitForExit(10000);
            }
            catch (Exception ex)
            {
                log.Warn("    تعذر إغلاق النسخة دي: " + ex.Message);
            }
        }
    }

    private void CopyProgramFiles()
    {
        Directory.CreateDirectory(InstallRoot);

        // A previous install hardened its own folders (the Launcher folder in particular) with a DACL
        // that does not inherit from Program Files. That is right for the installed product, but it can
        // leave the files unwritable for the next install, which then dies with "Access to the path ...
        // is denied" at the copy step. Reset the tree to the Program Files default first; the hardening
        // is applied again by InstallAgentService once the new files are in place.
        Run("icacls.exe", $"\"{InstallRoot}\" /reset /T /C /Q", required: false);
        var runningSetup = Environment.ProcessPath
            ?? throw new InvalidOperationException("مسار ملف التثبيت غير معروف.");
        var installedSetup = Path.Combine(InstallRoot, "GameDesk-Cyber-Setup.exe");
        if (!string.Equals(
                Path.GetFullPath(runningSetup),
                Path.GetFullPath(installedSetup),
                StringComparison.OrdinalIgnoreCase))
        {
            File.Copy(runningSetup, installedSetup, overwrite: true);
        }

        CopyTree(Path.Combine(stageDirectory, "Server"), Path.Combine(InstallRoot, "Server"));
        CopyTree(Path.Combine(stageDirectory, "Agent"), Path.Combine(InstallRoot, "Agent"));
        CopyTree(Path.Combine(stageDirectory, "Manager"), Path.Combine(InstallRoot, "Manager"));
        CopyTree(Path.Combine(stageDirectory, "Launcher"), Path.Combine(InstallRoot, "Launcher"));
    }

    private void InstallServerService(string host, X509Certificate2 certificate)
    {
        var programDataGameDesk = Path.Combine(ProgramDataDirectory, "GameDesk");
        Directory.CreateDirectory(programDataGameDesk);
        var certificatePath = Path.Combine(InstallRoot, "GameDeskCyberServer.cer");
        File.WriteAllBytes(certificatePath, certificate.Export(X509ContentType.Cert));

        CreateService(
            ServerService,
            "GameDesk Cyber Server",
            Path.Combine(InstallRoot, "Server", "GameDesk.Cyber.Server.exe"),
            @"NT AUTHORITY\LocalService",
            serviceSid: true);
        serverEnvironment = new[]
        {
            "GameDesk__Cyber__Network__Mode=Lan",
            $"GameDesk__Cyber__Network__Port={port}",
            $"GameDesk__Cyber__Tls__CertificateThumbprint={certificate.Thumbprint}",
            $"GameDesk__Cyber__BootstrapSecret={Convert.ToBase64String(RandomNumberGenerator.GetBytes(48))}",
            $"AllowedHosts={host};{Environment.MachineName};localhost;127.0.0.1"
        };
        SetServiceEnvironment(ServerService, serverEnvironment);

        var cyberDataDirectory = Path.Combine(programDataGameDesk, "Cyber");
        var cyberLogDirectory = Path.Combine(cyberDataDirectory, "Logs");
        Directory.CreateDirectory(cyberLogDirectory);
        LogAcls("قبل التأمين", programDataGameDesk, cyberDataDirectory, cyberLogDirectory);
        // Root only, on purpose: children inherit this DACL. The previous recursive rewrite (/T /C)
        // left the database and the Logs folder unopenable even for Administrators, which made the
        // server exit during EF Core migration and looked like a broken Windows service.
        Run("icacls.exe",
            $"\"{programDataGameDesk}\" /inheritance:r /grant:r *S-1-5-18:(OI)(CI)F *S-1-5-32-544:(OI)(CI)F *S-1-5-19:(OI)(CI)M \"NT SERVICE\\{ServerService}:(OI)(CI)M\"");
        LogAcls("بعد التأمين", programDataGameDesk, cyberDataDirectory, cyberLogDirectory);
        var setupLogDirectory = log.FilePath is null ? null : Path.GetDirectoryName(Path.GetFullPath(log.FilePath));
        var serverDataDirectory = Path.GetFullPath(Path.Combine(programDataGameDesk, "Cyber"));
        var serverDataPrefix = serverDataDirectory + Path.DirectorySeparatorChar;
        if (setupLogDirectory is not null && setupLogDirectory.StartsWith(serverDataPrefix, StringComparison.OrdinalIgnoreCase))
        {
            var setupLogUserSid = System.Security.Principal.WindowsIdentity.GetCurrent().User?.Value
                ?? throw new InvalidOperationException("هوية مستخدم المثبت مش معروفة عشان صلاحية قراءة اللوج.");
            // Keep private parent folders traversable, and let the operator read Setup's own log
            // after the recursive service-data ACL removes the user's inherited access.
            Run("icacls.exe", $"\"{programDataGameDesk}\" /grant *{setupLogUserSid}:(X)");
            Run("icacls.exe", $"\"{serverDataDirectory}\" /grant *{setupLogUserSid}:(X)");
            Run("icacls.exe", $"\"{setupLogDirectory}\" /grant *{setupLogUserSid}:(OI)(CI)RX /T /C");
        }
        GrantServerServiceAccessToPrivateKey(certificate);
    }

    private void InstallAgentService()
    {
        CreateService(
            AgentService,
            "GameDesk Cyber PC Agent",
            Path.Combine(InstallRoot, "Agent", "GameDesk.Cyber.Agent.exe"),
            "LocalSystem",
            serviceSid: false);
        Run("icacls.exe",
            $"\"{Path.Combine(InstallRoot, "Agent", "appsettings.json")}\" /inheritance:r /grant:r SYSTEM:R BUILTIN\\Administrators:F");
        Run("icacls.exe",
            $"\"{Path.Combine(InstallRoot, "Launcher")}\" /inheritance:r /grant:r *S-1-5-18:(OI)(CI)F *S-1-5-32-544:(OI)(CI)F *S-1-5-32-545:(OI)(CI)RX /T /C");
    }

    private void CreateShortcuts(string thumbprint)
    {
        CreateManagerShortcut();
        RegisterLauncherWatchdog();
        RegisterUninstaller(thumbprint);
    }

    /// <summary>
    /// Creates the owner on a fresh machine, or logs in the owner that is already stored on this one.
    /// The machine may already hold a shop database from an earlier install or a hand-run server; in
    /// that case the server answers 409 to the bootstrap call and only the stored owner's password can
    /// log in. That case must be named, not turned into a bare 401 after a pointless restart.
    /// </summary>
    private string BootstrapOwnerAndPair(InstallRequest request, string thumbprint)
    {
        using var client = ConnectToServer(request, thumbprint);
        var secret = ReadBootstrapSecret();
        var bootstrap = new
        {
            bootstrapSecret = secret,
            userName = request.OwnerUserName,
            displayName = request.OwnerDisplayName,
            password = request.OwnerPassword
        };

        var createdOwner = false;
        using (var response = SendJson(client, HttpMethod.Post, "api/v1/auth/bootstrap", bootstrap))
        {
            if (response.StatusCode == HttpStatusCode.Conflict)
            {
                // 409 means the shop database already holds an owner. Keep the existing owner row and
                // try the password that was entered for it, instead of assuming setup just failed.
                log.Info("    OWNER-ALREADY-EXISTS");
                log.Warn(
                    "    الجهاز دا عليه حساب مالك من تثبيت أو تشغيل سابق (السيرفر رد 409)، فمش هينشئ حساب جديد. " +
                    "هنجرّب ندخل بحساب المالك الموجود بنفس البيانات اللي اتكتبت.");
            }
            else if (!response.IsSuccessStatusCode)
            {
                throw new InvalidOperationException(
                    "تعذر إنشاء حساب المالك الأول. " + DescribeResponse(response));
            }
            else
            {
                createdOwner = true;
                log.Info($"    رد إنشاء حساب المالك: {(int)response.StatusCode}.");
            }
        }

        var accessToken = LoginAsOwner(client, request, ownerAlreadyExisted: !createdOwner);
        client.DefaultRequestHeaders.Authorization =
            new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", accessToken);

        string code;
        using (var response = SendJson(client, HttpMethod.Post, "api/v1/devices/pairing-invitations", null))
        {
            if (!response.IsSuccessStatusCode)
            {
                throw new InvalidOperationException(
                    "تعذر إنشاء دعوة ربط الجهاز. " + DescribeResponse(response));
            }

            using var document = JsonDocument.Parse(ReadBody(response));
            code = document.RootElement.TryGetProperty("code", out var value)
                ? value.GetString() ?? string.Empty
                : string.Empty;
            if (string.IsNullOrWhiteSpace(code))
            {
                throw new InvalidOperationException("السيرفر ما رجعش كود ربط صالح.");
            }
        }

        if (createdOwner)
        {
            // The one-time secret is only usable until an owner exists; after that the endpoint answers
            // 409, so the running server no longer needs it. Removing it from the service registry keeps
            // it out of the next boot without restarting the server in the middle of setup.
            RemoveBootstrapSecret();
            log.Info("    اتشال مفتاح الإعداد الأول من إعدادات الخدمة.");
        }

        log.Info("    اتعمل حساب المالك ودعوة ربط الجهاز.");
        return code;
    }

    /// <summary>
    /// Logs the owner in. A 401 is final: it means the credentials do not match the owner row that is
    /// stored on this machine, and retrying the same password cannot change that. Transport failures
    /// are retried, because a server that is still warming up refuses the connection, not the password.
    /// </summary>
    private string LoginAsOwner(HttpClient client, InstallRequest request, bool ownerAlreadyExisted)
    {
        Exception? lastTransportError = null;
        for (var attempt = 1; attempt <= 3; attempt++)
        {
            try
            {
                using var response = SendJson(client, HttpMethod.Post, "api/v1/auth/login", new
                {
                    userName = request.OwnerUserName,
                    password = request.OwnerPassword
                });

                if (response.StatusCode == HttpStatusCode.Unauthorized)
                {
                    if (ownerAlreadyExisted)
                    {
                        log.Info("    OWNER-PASSWORD-MISMATCH");
                        throw new OwnerPasswordMismatchException(request.OwnerUserName);
                    }

                    throw new InvalidOperationException(
                        "اتعمل حساب المالك، بس السيرفر رفض تسجيل الدخول بيه (401). " +
                        "ابعت ملف السجل ده.");
                }

                if (!response.IsSuccessStatusCode)
                {
                    throw new InvalidOperationException(
                        "تعذر تسجيل الدخول بحساب المالك. " + DescribeResponse(response));
                }

                using var document = JsonDocument.Parse(ReadBody(response));
                var token = document.RootElement.TryGetProperty("accessToken", out var value)
                    ? value.GetString()
                    : null;
                if (string.IsNullOrWhiteSpace(token))
                {
                    throw new InvalidOperationException("السيرفر ما رجعش رمز دخول صالح لحساب المالك.");
                }

                return token!;
            }
            catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException)
            {
                lastTransportError = ex;
                log.Warn(
                    $"    محاولة تسجيل الدخول {attempt} ما وصلتش للسيرفر: {ex.GetType().Name}: {ex.Message}");
                if (attempt < 3)
                {
                    WaitUntilReady(client, TimeSpan.FromSeconds(30));
                }
            }
        }

        throw new InvalidOperationException(
            "تعذر تسجيل الدخول بحساب المالك. السيرفر شغال بس مش رادّ على https://127.0.0.1:" + port +
            "/api/v1/auth/login.", lastTransportError);
    }

    /// <summary>
    /// A machine that was set up before keeps its shop database in ProgramData, including the owner
    /// row. Installing over it cannot create a new owner (409) and cannot log in with a new password
    /// (401), so an operator who asks to start clean gets the old database moved aside, never deleted.
    /// </summary>
    private void PrepareShopDatabase(InstallRequest request)
    {
        var directory = Path.Combine(ProgramDataDirectory, "GameDesk", "Cyber");
        var database = Path.Combine(directory, DatabaseFileName);
        if (!File.Exists(database))
        {
            log.Info("    مفيش قاعدة بيانات قديمة، التثبيت هيبدأ بقاعدة جديدة.");
            return;
        }

        if (!request.ResetExistingData)
        {
            log.Info(
                "    فيه قاعدة بيانات موجودة من تثبيت سابق، هنسيبها زي ما هي. " +
                "لو كلمة مرور المالك القديمة مش معروفة، شغّل التثبيت تاني ببداية جديدة.");
            return;
        }

        var backupDirectory = Path.Combine(
            directory,
            "Backups",
            "before-reset-" + DateTime.Now.ToString("yyyyMMdd-HHmmss"));
        Directory.CreateDirectory(backupDirectory);
        var moved = 0;
        foreach (var suffix in new[] { string.Empty, "-wal", "-shm" })
        {
            var source = database + suffix;
            if (!File.Exists(source))
            {
                continue;
            }

            try
            {
                File.Move(source, Path.Combine(backupDirectory, Path.GetFileName(source)), overwrite: true);
                moved++;
            }
            catch (Exception ex)
            {
                throw new InvalidOperationException(
                    "تعذر نقل قاعدة البيانات القديمة إلى " + backupDirectory + ": " + ex.Message, ex);
            }
        }

        ClearAgentIdentity();
        log.Info("    DATABASE-RESET files=" + moved + " backup=" + backupDirectory);
        log.Warn(
            "    اتنقلت قاعدة البيانات القديمة لنسخة احتياطية في: " + backupDirectory +
            "، والتثبيت هينشئ قاعدة جديدة وحساب مالك جديد.");
    }

    /// <summary>
    /// The Agent keeps its own device credential under the service account's profile. A fresh shop
    /// database knows nothing about that credential, so the Agent would keep presenting a token the
    /// server cannot find and never appear online. Starting clean therefore also clears the stored
    /// device identity, which makes the Agent enroll again with the pairing code from this install.
    /// </summary>
    private void ClearAgentIdentity()
    {
        var windows = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
        var candidates = new List<string>();
        if (!string.IsNullOrWhiteSpace(windows))
        {
            candidates.Add(Path.Combine(
                windows, "System32", "config", "systemprofile",
                "AppData", "Local", "GameDesk", "Cyber", "Agent", "identity.bin"));
        }

        var localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        if (!string.IsNullOrWhiteSpace(localAppData))
        {
            candidates.Add(Path.Combine(localAppData, "GameDesk", "Cyber", "Agent", "identity.bin"));
        }

        foreach (var path in candidates)
        {
            if (!File.Exists(path))
            {
                continue;
            }

            for (var attempt = 1; attempt <= 5; attempt++)
            {
                try
                {
                    File.Delete(path);
                    log.Info("    AGENT-IDENTITY-CLEARED " + path);
                    break;
                }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
                {
                    if (attempt == 5)
                    {
                        log.Warn(
                            "    تعذر مسح هوية الجهاز القديمة " + path + ": " + ex.Message +
                            ". لو الجهاز ما ظهرش Online بعد التثبيت، اقفل خدمة GameDeskCyberAgent وامسح الملف ده وشغّلها تاني.");
                    }
                    else
                    {
                        Thread.Sleep(500);
                    }
                }
            }
        }
    }

    private static string DescribeResponse(HttpResponseMessage response)
    {
        var reason = string.IsNullOrWhiteSpace(response.ReasonPhrase)
            ? string.Empty
            : " " + response.ReasonPhrase.Trim();
        var body = string.Empty;
        try
        {
            body = ReadBody(response).Trim();
        }
        catch (Exception)
        {
            // A body that cannot be read must not hide the status code.
        }

        if (body.Length > 300)
        {
            body = body[..300] + "…";
        }

        return $"السيرفر رد بكود {(int)response.StatusCode}{reason}." +
               (body.Length == 0 ? string.Empty : " الرد: " + body);
    }

    private HttpClient ConnectToServer(InstallRequest request, string thumbprint)
    {
        var candidates = new List<string> { "127.0.0.1", "localhost" };
        if (!candidates.Contains(request.Host, StringComparer.OrdinalIgnoreCase))
        {
            candidates.Add(request.Host);
        }

        var failures = new List<string>();
        foreach (var candidate in candidates)
        {
            var client = CreateServerClient(candidate, thumbprint, TimeSpan.FromSeconds(15));

            if (WaitUntilReady(client, TimeSpan.FromSeconds(120)))
            {
                log.Info($"    السيرفر رد على https://{candidate}:{port}.");
                return client;
            }

            failures.Add($"https://{candidate}:{port}");
            client.Dispose();
        }

        throw new InvalidOperationException(
            "السيرفر ما ردش على فحص الجاهزية (/health/ready) خلال دقيقتين لكل عنوان. جرّبنا: " +
            string.Join("، ", failures) +
            ". شوف آخر سطور السيرفر في Event Viewer أو اللوج، أو جرّب تشغيله من سطر الأوامر.");
    }

    private HttpClient CreateServerClient(string hostName, string thumbprint, TimeSpan timeout)
    {
        var handler = new HttpClientHandler
        {
            ServerCertificateCustomValidationCallback = (_, certificate, _, _) =>
                certificate is not null &&
                string.Equals(certificate.GetCertHashString(), thumbprint, StringComparison.OrdinalIgnoreCase)
        };
        return new HttpClient(handler)
        {
            BaseAddress = new Uri($"https://{hostName}:{port}/"),
            Timeout = timeout
        };
    }

    private bool WaitUntilReady(HttpClient client, TimeSpan budget)
    {
        var deadline = DateTime.UtcNow + budget;
        while (DateTime.UtcNow < deadline)
        {
            if (IsReady(client))
            {
                return true;
            }

            Thread.Sleep(1000);
        }

        return IsReady(client);
    }

    private static bool IsReady(HttpClient client)
    {
        try
        {
            using var response = client.Send(new HttpRequestMessage(HttpMethod.Get, "health/ready"));
            return response.IsSuccessStatusCode;
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException or InvalidOperationException)
        {
            return false;
        }
    }

    private static HttpResponseMessage SendJson(HttpClient client, HttpMethod method, string path, object? body)
    {
        var request = new HttpRequestMessage(method, path);
        if (body is not null)
        {
            request.Content = JsonContent.Create(body);
        }

        return client.Send(request);
    }

    private static string ReadBody(HttpResponseMessage response) =>
        response.Content.ReadAsStringAsync().GetAwaiter().GetResult();

    private string ReadBootstrapSecret()
    {
        using var key = Microsoft.Win32.Registry.LocalMachine.OpenSubKey($@"SYSTEM\CurrentControlSet\Services\{ServerService}");
        var values = key?.GetValue("Environment") as string[] ?? Array.Empty<string>();
        const string prefix = "GameDesk__Cyber__BootstrapSecret=";
        var entry = values.FirstOrDefault(value => value.StartsWith(prefix, StringComparison.Ordinal));
        return entry is null
            ? throw new InvalidOperationException("مفتاح إعداد المالك الأول مش موجود في إعدادات الخدمة.")
            : entry[prefix.Length..];
    }

    private void RemoveBootstrapSecret()
    {
        // The one-time bootstrap secret must not remain in the Service Control Manager registry.
        using var key = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(
            $@"SYSTEM\CurrentControlSet\Services\{ServerService}",
            writable: true);
        var current = key?.GetValue("Environment") as string[] ?? Array.Empty<string>();
        const string prefix = "GameDesk__Cyber__BootstrapSecret=";
        serverEnvironment = current.Where(value => !value.StartsWith(prefix, StringComparison.Ordinal)).ToArray();
        key?.SetValue(
            "Environment",
            serverEnvironment,
            Microsoft.Win32.RegistryValueKind.MultiString);

        // The machine-startup fallback script carries the same configuration, so scrub it there too.
        var scriptPath = StartupScriptPath(ServerService);
        if (File.Exists(scriptPath))
        {
            WriteStartupScript(scriptPath, ServerService, ServerExecutablePath);
        }
    }

    private void ConfigureAgent(InstallRequest request, string invitationCode)
    {
        var path = Path.Combine(InstallRoot, "Agent", "appsettings.json");
        using var document = JsonDocument.Parse(File.ReadAllText(path));
        var root = JsonNode.Parse(document.RootElement.GetRawText())
            ?? throw new InvalidOperationException("ملف إعدادات الجهاز مش مقروء: " + path);
        var section = root["GameDeskCyber"]
            ?? throw new InvalidOperationException("ملف إعدادات الجهاز ناقص قسم GameDeskCyber: " + path);
        section["ServerUrl"] = $"https://{request.Host}:{port}";
        section["PairingCode"] = string.IsNullOrWhiteSpace(request.PairingCode) ? invitationCode : request.PairingCode;
        section["DisplayName"] = request.DeviceName;
        File.WriteAllText(path, root.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
    }

    private X509Certificate2 EnsureServerCertificate(string dnsName)
    {
        using var store = new X509Store(StoreName.My, StoreLocation.LocalMachine);
        store.Open(OpenFlags.ReadWrite);
        var existing = store.Certificates.Cast<X509Certificate2>().FirstOrDefault(c =>
            c.FriendlyName == CertificateFriendlyName && c.HasPrivateKey &&
            c.NotAfter > DateTime.Now &&
            c.GetNameInfo(X509NameType.DnsName, forIssuer: false).Equals(dnsName, StringComparison.OrdinalIgnoreCase));
        if (existing is not null)
        {
            log.Info("    فيه شهادة صالحة موجودة، هنستخدمها.");
            return existing;
        }

        X509Certificate2 generated;
        try
        {
            generated = CreateServerCertificateWithCsp(dnsName);
        }
        catch (Exception ex) when (ex is CryptographicException or NotSupportedException)
        {
            log.Warn("    تعذر إنشاء شهادة بمخزن مفاتيح CAPI، هنجرّب مخزن مفاتيح CNG القابل للتصدير: " + ex.Message);
            generated = CreateServerCertificateWithCng(dnsName);
        }

        try
        {
            generated.FriendlyName = CertificateFriendlyName;
            store.Add(generated);
            return generated;
        }
        catch
        {
            generated.Dispose();
            throw;
        }
    }

    private X509Certificate2 CreateServerCertificateWithCsp(string dnsName)
    {
        // CreateSelfSigned copies the private key into the returned certificate. A machine CSP key
        // marked archivable can be copied on stock Windows, unlike a non-exportable CNG key.
        var parameters = new CspParameters(24)
        {
            KeyContainerName = "GameDeskCyber-" + Guid.NewGuid().ToString("N"),
            KeyNumber = (int)KeyNumber.Exchange,
            Flags = CspProviderFlags.UseMachineKeyStore | CspProviderFlags.UseArchivableKey
        };
        using var rsa = new RSACryptoServiceProvider(2048, parameters) { PersistKeyInCsp = true };
        try
        {
            return CreateServerCertificateRequest(dnsName, rsa)
                .CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-5), DateTimeOffset.UtcNow.AddYears(3));
        }
        catch
        {
            rsa.PersistKeyInCsp = false;
            throw;
        }
    }

    private X509Certificate2 CreateServerCertificateWithCng(string dnsName)
    {
        var keyParameters = new CngKeyCreationParameters
        {
            Provider = CngProvider.MicrosoftSoftwareKeyStorageProvider,
            KeyCreationOptions = CngKeyCreationOptions.MachineKey,
            ExportPolicy = CngExportPolicies.AllowExport | CngExportPolicies.AllowPlaintextExport,
            KeyUsage = CngKeyUsages.AllUsages
        };
        using var cngKey = CngKey.Create(CngAlgorithm.Rsa, null, keyParameters);
        using var rsa = new RSACng(cngKey);
        return CreateServerCertificateRequest(dnsName, rsa)
            .CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-5), DateTimeOffset.UtcNow.AddYears(3));
    }

    private CertificateRequest CreateServerCertificateRequest(string dnsName, RSA rsa)
    {
        var request = new CertificateRequest($"CN={dnsName}", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        var san = new SubjectAlternativeNameBuilder();
        san.AddDnsName(dnsName);
        san.AddDnsName(Environment.MachineName);
        san.AddDnsName("localhost");
        san.AddIpAddress(IPAddress.Loopback);
        request.CertificateExtensions.Add(san.Build());
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            new OidCollection { new("1.3.6.1.5.5.7.3.1") }, critical: false));
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, critical: true));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(
            X509KeyUsageFlags.DigitalSignature | X509KeyUsageFlags.KeyEncipherment, critical: true));
        return request;
    }

    private void GrantServerServiceAccessToPrivateKey(X509Certificate2 certificate)
    {
        using var privateKey = certificate.GetRSAPrivateKey()
            ?? throw new InvalidOperationException("الشهادة مالهاش مفتاح خاص على الجهاز ده.");
        var localServiceSid = new SecurityIdentifier(WellKnownSidType.LocalServiceSid, null);
        var serviceSid = (SecurityIdentifier)new NTAccount("NT SERVICE\\" + ServerService)
            .Translate(typeof(SecurityIdentifier));

        if (privateKey is RSACng cng)
        {
            var providerName = cng.Key.Provider.Provider ?? string.Empty;
            log.Info("    مزود مفتاح الشهادة: " + providerName);
            if (IsLegacyCspProvider(providerName))
            {
                var uniqueName = cng.Key.UniqueName;
                if (string.IsNullOrWhiteSpace(uniqueName))
                    throw new InvalidOperationException("مفتاح CSP مالوش اسم حاوية فريد.");
                var machineKeyPath = Path.Combine(
                    ProgramDataDirectory, "Microsoft", "Crypto", "RSA", "MachineKeys", uniqueName);
                GrantPrivateKeyFileReadAccess(machineKeyPath);
                return;
            }

            GrantCngKeyReadAccess(cng.Key, localServiceSid, serviceSid);
            return;
        }

        if (privateKey is RSACryptoServiceProvider csp)
        {
            var uniqueName = csp.CspKeyContainerInfo.UniqueKeyContainerName;
            if (string.IsNullOrWhiteSpace(uniqueName))
                throw new InvalidOperationException("مفتاح CSP مالوش اسم حاوية فريد.");
            var machineKeyPath = Path.Combine(
                ProgramDataDirectory, "Microsoft", "Crypto", "RSA", "MachineKeys", uniqueName);
            GrantPrivateKeyFileReadAccess(machineKeyPath);
            return;
        }

        throw new InvalidOperationException("نوع مفتاح الشهادة مش مدعوم على الجهاز ده: " + privateKey.GetType().Name);
    }

    private static bool IsLegacyCspProvider(string providerName) =>
        providerName.Contains("Cryptographic Provider", StringComparison.OrdinalIgnoreCase) &&
        !providerName.Contains("Key Storage Provider", StringComparison.OrdinalIgnoreCase);

    private void GrantPrivateKeyFileReadAccess(string path)
    {
        if (!File.Exists(path))
            throw new FileNotFoundException("ملف مفتاح CSP الخاص بالشهادة مش موجود.", path);
        Run("icacls.exe", $"\"{path}\" /grant *S-1-5-19:R \"NT SERVICE\\{ServerService}:R\"");
    }

    private static void GrantCngKeyReadAccess(CngKey key, params SecurityIdentifier[] identities)
    {
        const string securityDescriptorProperty = "Security Descr";
        const CngPropertyOptions daclSecurityInformation = (CngPropertyOptions)4;
        var currentProperty = key.GetProperty(securityDescriptorProperty, daclSecurityInformation);
        var descriptorBytes = currentProperty.GetValue()
            ?? throw new InvalidOperationException("مفتاح الشهادة مش بيرجع واصف الصلاحيات.");
        var descriptor = new CommonSecurityDescriptor(false, false, descriptorBytes, 0);
        var dacl = descriptor.DiscretionaryAcl
            ?? throw new InvalidOperationException("مفتاح الشهادة ملوش قائمة صلاحيات قابلة للتعديل.");

        foreach (var identity in identities)
        {
            dacl.AddAccess(
                AccessControlType.Allow,
                identity,
                (int)FileSystemRights.Read,
                InheritanceFlags.None,
                PropagationFlags.None);
        }

        var updatedDescriptor = new byte[descriptor.BinaryLength];
        descriptor.GetBinaryForm(updatedDescriptor, 0);
        key.SetProperty(new CngProperty(
            securityDescriptorProperty,
            updatedDescriptor,
            CngPropertyOptions.Persist | daclSecurityInformation));
    }

    private void TrustCertificate(X509Certificate2 certificate)
    {
        using var root = new X509Store(StoreName.Root, StoreLocation.LocalMachine);
        root.Open(OpenFlags.ReadWrite);
        if (!root.Certificates.Cast<X509Certificate2>().Any(c => c.Thumbprint == certificate.Thumbprint))
        {
            root.Add(X509CertificateLoader.LoadCertificate(certificate.RawData));
        }
    }

    private void LogAcls(string title, params string[] paths)
    {
        log.Info("    صلاحيات " + title + ":");
        foreach (var path in paths)
        {
            var result = Run("icacls.exe", $"\"{path}\"", required: false);
            var text = result.Output.Length == 0 ? "(بدون خرج)" : result.Output;
            log.Info("    " + path + Environment.NewLine + "      " +
                     text.Replace(Environment.NewLine, Environment.NewLine + "      "));
        }
    }

    private void CreateService(string name, string display, string executable, string account, bool serviceSid)
    {
        if (!File.Exists(executable))
        {
            throw new FileNotFoundException("ملفات أحد المكونات مش موجودة.", executable);
        }

        var exists = Run("sc.exe", $"query {name}", required: false);
        if (exists.ExitCode == 0)
        {
            Run("sc.exe", $"config {name} binPath= \"{executable}\" DisplayName= \"{display}\" start= delayed-auto obj= \"{account}\"");
        }
        else
        {
            Run("sc.exe", $"create {name} binPath= \"{executable}\" DisplayName= \"{display}\" start= delayed-auto obj= \"{account}\"");
        }

        Run("sc.exe", $"description {name} \"{display}\"");
        Run("sc.exe", $"failure {name} reset= 86400 actions= restart/5000/restart/30000/restart/60000");
        Run("sc.exe", $"failureflag {name} 1");
        if (serviceSid)
        {
            Run("sc.exe", $"sidtype {name} unrestricted");
        }
    }

    private static void SetServiceEnvironment(string service, string[] values)
    {
        using var key = Microsoft.Win32.Registry.LocalMachine.CreateSubKey(
            $@"SYSTEM\CurrentControlSet\Services\{service}",
            writable: true);
        key!.SetValue("Environment", values, Microsoft.Win32.RegistryValueKind.MultiString);
    }

    private void CreateFirewallRule()
    {
        Run("netsh.exe", $"advfirewall firewall delete rule name=\"{FirewallRule}\"", required: false);
        Run("netsh.exe",
            $"advfirewall firewall add rule name=\"{FirewallRule}\" dir=in action=allow protocol=TCP localport={port} remoteip=localsubnet profile=domain,private");
    }

    private void CreateManagerShortcut()
    {
        var shortcut = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonPrograms),
            "GameDesk Cyber Manager.lnk");
        Directory.CreateDirectory(Path.GetDirectoryName(shortcut)!);
        var script = Type.GetTypeFromProgID("WScript.Shell")
            ?? throw new InvalidOperationException("Windows Script Host مش متاح على الجهاز ده.");
        dynamic shell = Activator.CreateInstance(script)!;
        dynamic link = shell.CreateShortcut(shortcut);
        link.TargetPath = InstalledManagerPath;
        link.WorkingDirectory = Path.Combine(InstallRoot, "Manager");
        link.Description = "GameDesk Cyber shop Manager";
        link.Save();
    }

    private void RegisterLauncherWatchdog()
    {
        var startup = Environment.GetFolderPath(Environment.SpecialFolder.CommonStartup);
        Directory.CreateDirectory(startup);
        var script = Type.GetTypeFromProgID("WScript.Shell")
            ?? throw new InvalidOperationException("Windows Script Host مش متاح على الجهاز ده.");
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
        using var key = Microsoft.Win32.Registry.LocalMachine.CreateSubKey(
            @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\GameDeskCyber",
            writable: true);
        key!.SetValue("DisplayName", "GameDesk Cyber");
        key.SetValue("DisplayVersion", "1.0.0");
        key.SetValue("Publisher", "GameDesk");
        key.SetValue("InstallLocation", InstallRoot);
        key.SetValue("CertificateThumbprint", thumbprint);
        key.SetValue("UninstallString", $"\"{Path.Combine(InstallRoot, "GameDesk-Cyber-Setup.exe")}\" --uninstall");
        key.SetValue("NoModify", 1, Microsoft.Win32.RegistryValueKind.DWord);
        key.SetValue("NoRepair", 1, Microsoft.Win32.RegistryValueKind.DWord);
    }

    private static string? ReadUninstallThumbprint()
    {
        using var key = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(
            @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\GameDeskCyber");
        return key?.GetValue("CertificateThumbprint") as string;
    }

    private static void RemoveCertificate(StoreName storeName, string thumbprint)
    {
        using var store = new X509Store(storeName, StoreLocation.LocalMachine);
        store.Open(OpenFlags.ReadWrite);
        foreach (var certificate in store.Certificates
                     .Cast<X509Certificate2>()
                     .Where(c => c.Thumbprint == thumbprint)
                     .ToArray())
        {
            store.Remove(certificate);
        }
    }

    private static string ServerExecutablePath => Path.Combine(InstallRoot, "Server", "GameDesk.Cyber.Server.exe");

    private static string AgentExecutablePath => Path.Combine(InstallRoot, "Agent", "GameDesk.Cyber.Agent.exe");

    private static string StartupScriptPath(string service) => Path.Combine(
        InstallRoot,
        service == ServerService ? "Server" : "Agent",
        "start-at-machine-startup.cmd");

    private void StartServerForTheFirstTime(string thumbprint)
    {
        serverStartMode = EnsureComponentRunning(
            "السيرفر",
            ServerService,
            ServerStartupTask,
            ServerExecutablePath,
            waitForPort: true,
            thumbprint);
        RecordStartupPath("server", serverStartMode);
    }

    private void StartAgentForTheFirstTime()
    {
        var agentStartMode = EnsureComponentRunning(
            "برنامج الجهاز",
            AgentService,
            AgentStartupTask,
            AgentExecutablePath,
            waitForPort: false);
        RecordStartupPath("agent", agentStartMode);
    }

    /// <summary>
    /// Starts one installed component. The Windows service is the primary path. When the service
    /// does not come up (for example SCM error 1053), the component is registered to start with the
    /// machine as SYSTEM and started that way, so a failed service never blocks the whole install.
    /// The path that was used is logged and written to startup-paths.json.
    /// </summary>
    private ComponentStartMode EnsureComponentRunning(
        string label,
        string service,
        string taskName,
        string executable,
        bool waitForPort,
        string? thumbprint = null)
    {
        Run("sc.exe", $"qc {service}", required: false);
        var serviceStart = Run("sc.exe", $"start {service}", required: false);
        if (WaitForComponent(executable, waitForPort, TimeSpan.FromSeconds(150), thumbprint))
        {
            log.Info($"    {label} شغال كخدمة ويندوز ({service}).");
            return ComponentStartMode.Service;
        }

        log.Warn(
            $"    {label} ما اشتغلتش كخدمة ويندوز. الحالة: {GetServiceState(service)}. خرج sc start: {Trim(serviceStart.Output)}");
        Run("sc.exe", $"queryex {service}", required: false);
        log.Warn(
            $"    هنشغل {label} بمهمة بدء تشغيل مع ويندوز بصلاحيات SYSTEM ({taskName}) لحد ما سبب فشل الخدمة يتصلح.");

        // Leave the broken service as manual so Windows does not retry it at every boot.
        Run("sc.exe", $"config {service} start= demand", required: false);
        RegisterStartupTask(taskName, service, executable);
        Run("schtasks.exe", $"/Run /TN \"{taskName}\"", timeoutSeconds: 60);
        Thread.Sleep(3000);
        var taskQuery = Run("schtasks.exe", $"/Query /TN \"{taskName}\" /V /FO LIST", required: false);
        log.Info("    حالة مهمة بدء التشغيل بعد التشغيل: " + Trim(taskQuery.Output));
        if (WaitForComponent(executable, waitForPort, TimeSpan.FromSeconds(180), thumbprint))
        {
            log.Info($"    {label} شغال من مهمة بدء التشغيل {taskName}.");
            return ComponentStartMode.StartupTask;
        }

        Run("schtasks.exe", $"/Query /TN \"{taskName}\" /V /FO LIST", required: false);
        log.Warn("    آخر سطور لوج تشغيل المهمة: " + ReadStartupLogTail(service));
        throw new InvalidOperationException(
            $"{label} ما اشتغلش لا كخدمة ويندوز ولا بمهمة بدء التشغيل {taskName}. " +
            "راجع ProgramData\\GameDesk\\Cyber\\Logs (ومنها service-startup.log) واللوج ده.");
    }

    private void StopComponent(string service, string taskName)
    {
        Run("schtasks.exe", $"/End /TN \"{taskName}\"", required: false);
        Run("sc.exe", $"stop {service}", required: false);
        Thread.Sleep(1200);
    }

    private void StopLingeringProcess(string processName)
    {
        foreach (var process in Process.GetProcessesByName(processName))
        {
            try
            {
                log.Info($"    إغلاق نسخة شغالة من {processName} (PID {process.Id}).");
                process.Kill(entireProcessTree: true);
                process.WaitForExit(10000);
            }
            catch (Exception ex)
            {
                log.Warn($"    تعذر إغلاق {processName} (PID {process.Id}): {ex.Message}");
            }
        }
    }

    private bool WaitForComponent(
        string executable,
        bool waitForPort,
        TimeSpan budget,
        string? thumbprint = null)
    {
        // The SCM state is not readiness: the server reports START_PENDING for as long as it takes to
        // migrate the shop database, and it can stay pending well past a service's own wait hint. Poll
        // the server's own readiness endpoint instead of trusting sc.exe or an open TCP port.
        using var probe = thumbprint is null
            ? null
            : CreateServerClient("127.0.0.1", thumbprint, TimeSpan.FromSeconds(5));
        var deadline = DateTime.UtcNow + budget;
        while (DateTime.UtcNow < deadline)
        {
            if (IsComponentReady(executable, waitForPort, probe))
            {
                return true;
            }

            Thread.Sleep(1000);
        }

        return IsComponentReady(executable, waitForPort, probe);
    }

    private bool IsComponentReady(string executable, bool waitForPort, HttpClient? probe)
    {
        if (!waitForPort)
        {
            return IsComponentProcessRunning(executable);
        }

        return probe is not null ? IsReady(probe) : IsPortListening(port);
    }

    private static bool IsComponentProcessRunning(string executable) =>
        Process.GetProcessesByName(Path.GetFileNameWithoutExtension(executable)).Length > 0;

    private string GetServiceState(string service)
    {
        var (exitCode, output) = Run("sc.exe", $"queryex {service}", required: false);
        if (exitCode != 0)
        {
            return "مش موجودة";
        }

        foreach (var line in output.Split('\n'))
        {
            var trimmed = line.Trim();
            if (!trimmed.StartsWith("STATE", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            var tokens = trimmed.Split(new[] { ' ', '\t', ':' }, StringSplitOptions.RemoveEmptyEntries);
            return tokens.Length > 0 ? tokens[^1] : trimmed;
        }

        return "غير معروفة";
    }

    private static string StartupLogPath(string service) => Path.Combine(
        ProgramDataDirectory,
        "GameDesk",
        "Cyber",
        "Logs",
        service == ServerService ? "server-task-startup.log" : "agent-task-startup.log");

    private static string ReadStartupLogTail(string service)
    {
        var path = StartupLogPath(service);
        try
        {
            if (!File.Exists(path))
            {
                return "(مفيش لوج في " + path + ")";
            }

            var lines = File.ReadAllLines(path);
            var tail = lines.Skip(Math.Max(0, lines.Length - 40));
            return Environment.NewLine + "    " + string.Join(Environment.NewLine + "    ", tail);
        }
        catch (Exception ex)
        {
            return "(تعذر قراءة اللوج: " + ex.Message + ")";
        }
    }

    private void RegisterStartupTask(string taskName, string service, string executable)
    {
        var scriptPath = StartupScriptPath(service);
        WriteStartupScript(scriptPath, service, executable);
        var xmlPath = Path.Combine(Path.GetTempPath(), taskName + ".xml");
        File.WriteAllText(
            xmlPath,
            BuildStartupTaskXml(taskName, scriptPath, Path.GetDirectoryName(executable)!),
            Encoding.Unicode);
        Run("schtasks.exe", $"/Create /TN \"{taskName}\" /XML \"{xmlPath}\" /F", timeoutSeconds: 60);
        log.Info($"    اتعملت مهمة بدء التشغيل {taskName} وبتشغل: {scriptPath}");
    }

    private void WriteStartupScript(string path, string service, string executable)
    {
        var logDirectory = Path.Combine(ProgramDataDirectory, "GameDesk", "Cyber", "Logs");
        Directory.CreateDirectory(logDirectory);
        var startupLog = StartupLogPath(service);
        var builder = new StringBuilder();
        builder.AppendLine("@echo off");
        builder.AppendLine("rem GameDesk Cyber machine-startup fallback. The Windows service stays the primary path.");
        builder.AppendLine("setlocal");
        builder.AppendLine($"cd /d \"{Path.GetDirectoryName(executable)}\"");
        if (service == ServerService)
        {
            foreach (var value in serverEnvironment)
            {
                var separator = value.IndexOf('=');
                if (separator <= 0)
                {
                    continue;
                }

                builder.AppendLine($"set \"{value[..separator]}={value[(separator + 1)..]}\"");
            }
        }

        builder.AppendLine($"\"{executable}\" >> \"{startupLog}\" 2>&1");
        File.WriteAllText(path, builder.ToString(), new UTF8Encoding(encoderShouldEmitUTF8Identifier: false));
    }

    private static string BuildStartupTaskXml(string taskName, string scriptPath, string workingDirectory) => $@"<?xml version=""1.0"" encoding=""UTF-16""?>
<Task version=""1.2"" xmlns=""http://schemas.microsoft.com/windows/2004/02/mit/task"">
  <RegistrationInfo>
    <Description>GameDesk Cyber machine-startup fallback ({taskName}). Setup uses it when the Windows service does not start.</Description>
  </RegistrationInfo>
  <Triggers>
    <BootTrigger>
      <Enabled>true</Enabled>
      <Delay>PT15S</Delay>
    </BootTrigger>
  </Triggers>
  <Principals>
    <Principal id=""Author"">
      <UserId>S-1-5-18</UserId>
      <RunLevel>HighestAvailable</RunLevel>
    </Principal>
  </Principals>
  <Settings>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <AllowHardTerminate>true</AllowHardTerminate>
    <StartWhenAvailable>true</StartWhenAvailable>
    <RunOnlyIfNetworkAvailable>false</RunOnlyIfNetworkAvailable>
    <IdleSettings>
      <StopOnIdleEnd>false</StopOnIdleEnd>
      <RestartOnIdle>false</RestartOnIdle>
    </IdleSettings>
    <AllowStartOnDemand>true</AllowStartOnDemand>
    <Enabled>true</Enabled>
    <Hidden>false</Hidden>
    <RunOnlyIfIdle>false</RunOnlyIfIdle>
    <WakeToRun>false</WakeToRun>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
    <Priority>7</Priority>
    <RestartOnFailure>
      <Interval>PT1M</Interval>
      <Count>3</Count>
    </RestartOnFailure>
  </Settings>
  <Actions Context=""Author"">
    <Exec>
      <Command>cmd.exe</Command>
      <Arguments>/c ""{scriptPath}""</Arguments>
      <WorkingDirectory>{workingDirectory}</WorkingDirectory>
    </Exec>
  </Actions>
</Task>";

    private void RecordStartupPath(string component, ComponentStartMode mode)
    {
        var value = mode == ComponentStartMode.Service ? "service" : "startup-task";
        log.Info($"    STARTUP-PATH {component}={value}");
        var directory = Path.Combine(ProgramDataDirectory, "GameDesk", "Cyber");
        Directory.CreateDirectory(directory);
        var path = Path.Combine(directory, StartupPathsFileName);
        JsonObject root;
        try
        {
            root = (File.Exists(path) ? JsonNode.Parse(File.ReadAllText(path)) as JsonObject : null) ?? new JsonObject();
        }
        catch (JsonException)
        {
            root = new JsonObject();
        }

        root[component] = value;
        root["recordedAtUtc"] = DateTimeOffset.UtcNow.ToString("O");
        File.WriteAllText(path, root.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
    }

    private static bool IsPortListening(int value) =>
        IPGlobalProperties.GetIPGlobalProperties()
            .GetActiveTcpListeners()
            .Any(endpoint => endpoint.Port == value);

    private static string ProgramDataDirectory
    {
        get
        {
            var path = Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData);
            return string.IsNullOrWhiteSpace(path) ? @"C:\ProgramData" : path;
        }
    }

    private static bool IsAdministrator()
    {
        using var identity = System.Security.Principal.WindowsIdentity.GetCurrent();
        return new System.Security.Principal.WindowsPrincipal(identity)
            .IsInRole(System.Security.Principal.WindowsBuiltInRole.Administrator);
    }

    private static void CopyTree(string source, string destination)
    {
        if (!Directory.Exists(source))
        {
            throw new DirectoryNotFoundException("حزمة المكونات مش مكتملة: " + source);
        }

        Directory.CreateDirectory(destination);
        foreach (var file in Directory.EnumerateFiles(source, "*", SearchOption.AllDirectories))
        {
            var target = Path.Combine(destination, Path.GetRelativePath(source, file));
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            if (IsSameFile(file, target))
            {
                continue;
            }

            CopyFileWithRetry(file, target);
        }
    }

    /// <summary>
    /// True when the installed file already holds exactly this build. Reinstalling the same version
    /// then rewrites nothing, which is both faster and immune to a file that a running process holds.
    /// </summary>
    private static bool IsSameFile(string source, string target)
    {
        try
        {
            var sourceInfo = new FileInfo(source);
            var targetInfo = new FileInfo(target);
            if (!targetInfo.Exists || sourceInfo.Length != targetInfo.Length)
            {
                return false;
            }

            return string.Equals(HashFile(source), HashFile(target), StringComparison.Ordinal);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    private static string HashFile(string path)
    {
        using var stream = File.Open(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
        using var sha = SHA256.Create();
        return Convert.ToHexString(sha.ComputeHash(stream));
    }

    private static void CopyFileWithRetry(string source, string target)
    {
        // Overwriting the old build is the whole point of a reinstall, so a file that is briefly held
        // (a shutting-down Agent, an antivirus scan, a read-only attribute) gets retried instead of
        // failing the install on the first refusal.
        Exception? last = null;
        for (var attempt = 1; attempt <= 10; attempt++)
        {
            try
            {
                if (File.Exists(target))
                {
                    var attributes = File.GetAttributes(target);
                    if ((attributes & FileAttributes.ReadOnly) != 0)
                    {
                        File.SetAttributes(target, attributes & ~FileAttributes.ReadOnly);
                    }
                }

                File.Copy(source, target, overwrite: true);
                return;
            }
            catch (Exception ex) when (ex is UnauthorizedAccessException or IOException)
            {
                last = ex;
                Thread.Sleep(500);
            }
        }

        throw new IOException(
            "تعذر نسخ " + target + " بعد 10 محاولات. اقفل أي نسخة شغالة من البرنامج وجرّب تاني. " +
            last?.Message, last);
    }

    private void TryDeleteDirectory(string path)
    {
        try
        {
            if (Directory.Exists(path))
            {
                Directory.Delete(path, recursive: true);
            }
        }
        catch (Exception ex)
        {
            log.Warn("تعذر حذف مجلد الاستخراج المؤقت: " + ex.Message);
        }
    }

    private static void TryDelete(string path)
    {
        try
        {
            if (File.Exists(path))
            {
                File.Delete(path);
            }
        }
        catch (Exception)
        {
            // Best effort cleanup only.
        }
    }

    /// <summary>
    /// Runs an external tool with asynchronous stream reads (so a chatty tool can never fill a
    /// pipe and hang the install) and a hard timeout.
    /// </summary>
    private (int ExitCode, string Output) Run(string file, string arguments, bool required = true, int timeoutSeconds = 180)
    {
        log.Info($"    > {Path.GetFileName(file)} {arguments}");
        var startInfo = new ProcessStartInfo(file, arguments)
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };

        var output = new StringBuilder();
        using var process = new Process { StartInfo = startInfo };
        process.OutputDataReceived += (_, e) => Append(output, e.Data);
        process.ErrorDataReceived += (_, e) => Append(output, e.Data);
        process.Start();
        process.BeginOutputReadLine();
        process.BeginErrorReadLine();
        if (!process.WaitForExit(timeoutSeconds * 1000))
        {
            try
            {
                process.Kill(entireProcessTree: true);
            }
            catch (Exception)
            {
                // The process may already be gone.
            }

            throw new TimeoutException($"{Path.GetFileName(file)} ما خلصش خلال {timeoutSeconds} ثانية.");
        }

        process.WaitForExit();
        string text;
        lock (output)
        {
            text = output.ToString().Trim();
        }

        log.Info($"    < {Path.GetFileName(file)} خرج بكود {process.ExitCode}.");
        if (text.Length > 0)
        {
            log.Info("    " + Trim(text));
        }

        if (required && process.ExitCode != 0)
        {
            throw new InvalidOperationException(
                $"{Path.GetFileName(file)} فشل ({process.ExitCode}): {Trim(text)}");
        }

        return (process.ExitCode, text);
    }

    private static void Append(StringBuilder builder, string? line)
    {
        if (line is null)
        {
            return;
        }

        lock (builder)
        {
            builder.AppendLine(line);
        }
    }

    private static string Trim(string text) =>
        text.Length <= 2000 ? text : text[..2000] + "…";

    private void Step(string title, Action action) => Step(title, () =>
    {
        action();
        return true;
    });

    private T Step<T>(string title, Func<T> action)
    {
        log.Info("==> " + title);
        var stopwatch = Stopwatch.StartNew();
        try
        {
            var value = action();
            log.Info($"    تم: {title} ({stopwatch.ElapsedMilliseconds} ms)");
            return value;
        }
        catch (Exception ex)
        {
            log.Error($"    فشل: {title} ({stopwatch.ElapsedMilliseconds} ms) - {ex.GetType().Name}: {ex.Message}");
            throw new SetupStepException(title, ex);
        }
    }
}

internal enum ComponentStartMode
{
    Service,
    StartupTask
}

internal sealed class SetupStepException : Exception
{
    public SetupStepException(string step, Exception innerException)
        : base(innerException.Message, innerException)
    {
        Step = step;
    }

    public string Step { get; }
}

/// <summary>
/// This machine already holds a shop database with an owner, and the password entered in the wizard
/// does not belong to that owner. The progress window turns this into a one-click "start clean"
/// retry, because nothing else can get past the stored owner row.
/// </summary>
internal sealed class OwnerPasswordMismatchException : InvalidOperationException
{
    public OwnerPasswordMismatchException(string userName)
        : base(
            "الجهاز دا عليه حساب مالك قديم (اسم الدخول: " + userName + ") بكلمة مرور مختلفة عن اللي كتبتها، " +
            "فالسيرفر رفض تسجيل الدخول (401). عشان تكمل: اكتب كلمة مرور المالك القديمة، " +
            "أو ابدأ من جديد — التثبيت بينقل قاعدة البيانات القديمة لنسخة احتياطية وبعدها بينشئ حساب جديد.")
    {
    }
}
