namespace GameDesk.Cyber.Manager;

/// <summary>
/// The Manager's entry point. A normal launch opens the window; <c>--verify-login</c> runs the login
/// path with no window at all, which is how the packaged installer proves that the desktop client can
/// sign in to the shop server it just installed.
/// </summary>
internal static class Program
{
    [STAThread]
    public static int Main(string[] args)
    {
        if (ManagerVerification.IsRequested(args))
            return ManagerVerification.Run(args);

        var application = new App();
        application.InitializeComponent();
        return application.Run();
    }
}
