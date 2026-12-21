using System.ComponentModel;
using System.Diagnostics;
using System.Security.Principal;

namespace GameDesk.Cyber.Setup;

internal static class Program
{
    private const string ProductName = "GameDesk Cyber";
    private const string MutexName = @"Global\GameDeskCyberSetup";

    private static SetupLog? currentLog;

    [STAThread]
    private static int Main(string[] args)
    {
        ApplicationConfiguration.Initialize();
        var options = SetupOptions.Parse(args);
        try
        {
            Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
            Application.ThreadException += (_, e) => ReportCrash(e.Exception, options.Silent);
            AppDomain.CurrentDomain.UnhandledException += (_, e) =>
                ReportCrash(e.ExceptionObject as Exception, options.Silent);

            currentLog = SetupLog.Create(options.Silent);
            currentLog.Info($"GameDesk Cyber Setup بدأ. args={FormatArgumentsForLog(args)}");
            currentLog.Info(
                $"المسار: {Environment.ProcessPath}، مسؤول: {IsAdministrator()}، ويندوز: {Environment.OSVersion}");

            if (!IsAdministrator())
            {
                if (options.Silent)
                {
                    currentLog.Error("التثبيت الصامت لازم يتشغل بصلاحيات مسؤول.");
                    return 1;
                }

                return RelaunchElevated(args);
            }

            using var instance = new Mutex(false, MutexName);
            var owned = false;
            try
            {
                owned = instance.WaitOne(TimeSpan.Zero);
            }
            catch (AbandonedMutexException)
            {
                owned = true;
            }

            if (!owned)
            {
                currentLog.Warn("فيه نسخة تانية من المثبت شغالة على نفس الجهاز.");
                if (!options.Silent)
                {
                    MessageBox.Show(
                        "المثبت شغال بالفعل في نافذة تانية. كمّل فيه، أو اقفله الأول وجرّب تاني.",
                        ProductName,
                        MessageBoxButtons.OK,
                        MessageBoxIcon.Warning);
                }

                return 2;
            }

            try
            {
                return Run(options);
            }
            finally
            {
                instance.ReleaseMutex();
            }
        }
        catch (Exception ex)
        {
            return Fail(ex, options.Silent);
        }
        finally
        {
            currentLog?.Dispose();
            currentLog = null;
        }
    }

    private static int Run(SetupOptions options)
    {
        var installer = new Installer(currentLog!);
        if (options.Uninstall)
        {
            installer.Uninstall(interactive: !options.Silent);
            return 0;
        }

        if (options.Silent)
        {
            var request = InstallRequest.FromOptions(options);
            var result = installer.Install(request);
            currentLog!.Info("التثبيت خلص. المدير: " + result.ManagerPath);
            currentLog.Info("كود ربط الجهاز: " + result.InvitationCode);
            return 0;
        }

        using var wizard = new SetupForm();
        if (wizard.ShowDialog() != DialogResult.OK)
        {
            currentLog!.Info("المستخدم قفل شاشة التثبيت قبل ما يبدأ.");
            return 0;
        }

        using var progress = new InstallProgressForm(wizard.Request, currentLog!);
        Application.Run(progress);
        return progress.ExitCode;
    }

    private static int RelaunchElevated(string[] args)
    {
        try
        {
            var startInfo = new ProcessStartInfo(Environment.ProcessPath!)
            {
                UseShellExecute = true,
                Verb = "runas",
                Arguments = string.Join(" ", args.Select(Quote))
            };
            using var child = Process.Start(startInfo);
            if (child is null)
            {
                currentLog!.Error("تعذر تشغيل نسخة بصلاحيات مسؤول.");
                return 1;
            }

            child.WaitForExit();
            return child.ExitCode;
        }
        catch (Win32Exception ex)
        {
            currentLog!.Error("تعذر رفع الصلاحيات: " + ex.Message);
            MessageBox.Show(
                "التثبيت محتاج صلاحيات مسؤول. وافقت على طلب ويندوز لما ظهر؟",
                ProductName,
                MessageBoxButtons.OK,
                MessageBoxIcon.Warning);
            return 3;
        }
    }

    private static int Fail(Exception exception, bool silent)
    {
        var step = exception is SetupStepException stepFailure ? stepFailure.Step : null;
        var message = step is null
            ? "التثبيت وقف: " + exception.Message
            : $"التثبيت وقف عند خطوة «{step}»: {exception.Message}";
        var logPath = currentLog?.FilePath;

        currentLog?.Error(message);
        currentLog?.Error(exception.ToString());
        if (silent)
        {
            Console.Error.WriteLine(message);
            Console.Error.WriteLine("log: " + (logPath ?? "none"));
            return 1;
        }

        MessageBox.Show(
            message + Environment.NewLine + Environment.NewLine +
            "ملف السجل: " + (logPath ?? "مش متاح") + Environment.NewLine +
            "ابعت الملف ده مع أي شكوى.",
            ProductName,
            MessageBoxButtons.OK,
            MessageBoxIcon.Error);
        return 1;
    }

    private static void ReportCrash(Exception? exception, bool silent)
    {
        if (exception is null)
        {
            return;
        }

        currentLog?.Error("خطأ غير متوقع: " + exception);
        if (silent)
        {
            Console.Error.WriteLine("unexpected: " + exception);
            return;
        }

        MessageBox.Show(
            "حصل خطأ غير متوقع في المثبت:" + Environment.NewLine + exception.Message +
            Environment.NewLine + Environment.NewLine + "ملف السجل: " + (currentLog?.FilePath ?? "مش متاح"),
            ProductName,
            MessageBoxButtons.OK,
            MessageBoxIcon.Error);
    }

    private static bool IsAdministrator()
    {
        using var identity = WindowsIdentity.GetCurrent();
        return new WindowsPrincipal(identity).IsInRole(WindowsBuiltInRole.Administrator);
    }

    private static string FormatArgumentsForLog(string[] args)
    {
        var safe = args.ToArray();
        for (var index = 0; index < safe.Length; index++)
        {
            var argument = safe[index];
            foreach (var sensitiveOption in new[] { "--password", "--pairing-code" })
            {
                if (argument.Equals(sensitiveOption, StringComparison.OrdinalIgnoreCase))
                {
                    if (index + 1 < safe.Length)
                    {
                        safe[index + 1] = "[REDACTED]";
                    }

                    break;
                }

                var prefix = sensitiveOption + "=";
                if (argument.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
                {
                    safe[index] = prefix + "[REDACTED]";
                    break;
                }
            }
        }

        return string.Join(' ', safe);
    }

    private static string Quote(string value) => "\"" + value.Replace("\"", "\\\"") + "\"";
}
