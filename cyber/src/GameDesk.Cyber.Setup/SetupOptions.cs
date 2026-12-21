namespace GameDesk.Cyber.Setup;

/// <summary>
/// Command line switches. The wizard is the normal entry point; the switches exist so an
/// unattended install can be proved on a clean machine by CI, and so a failed install can be
/// repeated with the same values from a log.
/// </summary>
internal sealed class SetupOptions
{
    public bool Silent { get; private set; }

    public bool Uninstall { get; private set; }

    public string? Host { get; private set; }

    public int? Port { get; private set; }

    public string? PairingCode { get; private set; }

    public string? DeviceName { get; private set; }

    public string? OwnerUserName { get; private set; }

    public string? OwnerDisplayName { get; private set; }

    public string? OwnerPassword { get; private set; }

    /// <summary>
    /// Start clean on a machine that already holds a shop database: the old database is moved to a
    /// backup folder and the owner account is created from scratch. Never implied by default.
    /// </summary>
    public bool ResetOwnerData { get; private set; }

    public static SetupOptions Parse(string[] args)
    {
        var options = new SetupOptions();
        var index = 0;
        while (index < args.Length)
        {
            var arg = args[index];
            switch (arg.ToLowerInvariant())
            {
                case "--silent":
                case "-s":
                    options.Silent = true;
                    index++;
                    break;
                case "--uninstall":
                    options.Uninstall = true;
                    index++;
                    break;
                case "--host":
                    options.Host = Take(args, ref index);
                    break;
                case "--port":
                    var port = Take(args, ref index);
                    options.Port = int.TryParse(port, out var parsedPort) ? parsedPort : null;
                    break;
                case "--pairing-code":
                    options.PairingCode = Take(args, ref index);
                    break;
                case "--device":
                    options.DeviceName = Take(args, ref index);
                    break;
                case "--owner-user":
                    options.OwnerUserName = Take(args, ref index);
                    break;
                case "--owner-name":
                    options.OwnerDisplayName = Take(args, ref index);
                    break;
                case "--password":
                    options.OwnerPassword = Take(args, ref index);
                    break;
                case "--reset-owner-data":
                    options.ResetOwnerData = true;
                    index++;
                    break;
                default:
                    index++;
                    break;
            }
        }

        return options;
    }

    private static string? Take(string[] args, ref int index)
    {
        if (index + 1 >= args.Length)
        {
            index++;
            return null;
        }

        index += 2;
        return args[index - 1];
    }
}
