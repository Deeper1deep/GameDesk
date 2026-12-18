using Microsoft.Extensions.Configuration;

namespace GameDesk.Cyber.Server;

public sealed class CyberNetworkOptions
{
    public const int DefaultLoopbackPort = 5180;

    public int Port { get; set; } = DefaultLoopbackPort;

    public int SafePort => Port is >= 1024 and <= 65535
        ? Port
        : throw new InvalidOperationException("GameDesk Cyber TCP port must be between 1024 and 65535.");

    public static CyberNetworkOptions FromConfiguration(IConfiguration configuration)
    {
        var options = new CyberNetworkOptions();
        configuration.GetSection("Cyber:Network").Bind(options);
        _ = options.SafePort;
        return options;
    }
}
