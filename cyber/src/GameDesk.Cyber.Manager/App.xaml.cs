using System.Windows;
using GameDesk.Cyber.Manager.Services;

namespace GameDesk.Cyber.Manager;

public partial class App : Application
{
    private const string CrashTitle = "GameDesk Cyber";
    private const string CrashMessage =
        "حصل خطأ غير متوقع والعملية ما تمتش. البرنامج لسه شغال. اتسجل تفصيل الخطأ في ملف السجل، ولو اتكرر ابعت الملف ده للمطوّر.";

    public App()
    {
        DispatcherUnhandledException += (_, args) =>
        {
            ManagerLog.Error("crash-ui", args.Exception);
            ShowCrashDialog();
            // Keep the window alive: the operator can save his work and retry the action.
            args.Handled = true;
        };

        AppDomain.CurrentDomain.UnhandledException += (_, args) =>
        {
            if (args.ExceptionObject is Exception exception)
                ManagerLog.Error("crash-domain", exception);
            else
                ManagerLog.Error("crash-domain", "Non-exception failure reported by the runtime.");
        };

        TaskScheduler.UnobservedTaskException += (_, args) =>
        {
            ManagerLog.Error("crash-task", args.Exception);
            args.SetObserved();
        };
    }

    private static void ShowCrashDialog()
    {
        try
        {
            MessageBox.Show(
                CrashMessage,
                CrashTitle,
                MessageBoxButton.OK,
                MessageBoxImage.Warning);
        }
        catch
        {
            // A failed dialog must not hide the fact that the failure was logged.
        }
    }
}
