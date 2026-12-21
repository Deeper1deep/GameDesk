using System.IO;
using GameDesk.Cyber.Manager.Presentation;
using GameDesk.Cyber.Manager.Services;

namespace GameDesk.Cyber.Manager;

/// <summary>
/// Headless sign-in used by the end-to-end install check. It runs the same address resolution and the
/// same CyberApiClient as the login screen, prints the address it resolved and what the server said,
/// and exits 0 only when the shop server accepted the credentials.
/// Exit codes: 0 signed in, 2 could not reach the server, 3 the server rejected the request,
/// 4 an unexpected failure.
/// </summary>
internal static class ManagerVerification
{
    private const string Flag = "--verify-login";

    public static bool IsRequested(string[] args) =>
        args.Any(argument => string.Equals(argument, Flag, StringComparison.OrdinalIgnoreCase));

    public static int Run(string[] args)
    {
        var address = Option(args, "--address") ?? ServerAddress.DefaultText;
        var userName = Option(args, "--user") ?? "owner";
        var password = Option(args, "--password") ?? string.Empty;
        var resultFile = Option(args, "--result-file");
        var output = new List<string> { "address=" + address };

        try
        {
            using var client = ServerConnection.ConnectAsync(address).GetAwaiter().GetResult();
            output.Add("resolved=" + client.ServerUrl.ToString().TrimEnd('/'));
            var login = client.LoginAsync(userName, password).GetAwaiter().GetResult();
            output.Add("login=ok");
            output.Add("role=" + login.Role);
            output.Add("display=" + login.DisplayName);
            return Write(output, resultFile, 0);
        }
        catch (ServerConnectionException exception)
        {
            output.Add("failure=" + exception.Failure);
            output.Add("message=" + ArabicErrors.Describe(exception));
            return Write(output, resultFile, 2);
        }
        catch (CyberApiException exception)
        {
            output.Add("failure=rejected");
            output.Add("status=" + (int?)exception.StatusCode);
            output.Add("message=" + ArabicErrors.Describe(exception));
            return Write(output, resultFile, 3);
        }
        catch (Exception exception)
        {
            output.Add("failure=unexpected");
            output.Add("message=" + ArabicErrors.Describe(exception));
            return Write(output, resultFile, 4);
        }
    }

    private static int Write(List<string> output, string? resultFile, int exitCode)
    {
        foreach (var line in output)
            Console.Out.WriteLine(line);
        Console.Out.Flush();

        if (!string.IsNullOrWhiteSpace(resultFile))
        {
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(resultFile))!);
                File.WriteAllLines(resultFile, output);
            }
            catch (IOException)
            {
                // The exit code and stdout still carry the result.
            }
        }

        return exitCode;
    }

    private static string? Option(string[] args, string name)
    {
        for (var index = 0; index < args.Length - 1; index++)
        {
            if (string.Equals(args[index], name, StringComparison.OrdinalIgnoreCase))
                return args[index + 1];
        }

        return null;
    }
}
