using GameDesk.Cyber.Server;
using Microsoft.Extensions.Configuration;
using Xunit;

namespace GameDesk.Cyber.Server.Tests;

public sealed class CyberNetworkOptionsTests
{
    [Fact]
    public void LoopbackPortDefaultsTo5180WhenNotConfigured()
    {
        var configuration = new ConfigurationBuilder().Build();

        var options = CyberNetworkOptions.FromConfiguration(configuration);

        Assert.Equal(5180, options.SafePort);
    }

    [Theory]
    [InlineData("5197")]
    [InlineData("6200")]
    public void ConfiguredLoopbackPortIsUsed(string configuredPort)
    {
        var configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["Cyber:Network:Port"] = configuredPort
            })
            .Build();

        var options = CyberNetworkOptions.FromConfiguration(configuration);

        Assert.Equal(int.Parse(configuredPort), options.SafePort);
    }

    [Theory]
    [InlineData("0")]
    [InlineData("65536")]
    public void InvalidConfiguredPortIsRejected(string configuredPort)
    {
        var configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?>
            {
                ["Cyber:Network:Port"] = configuredPort
            })
            .Build();

        Assert.Throws<InvalidOperationException>(() => CyberNetworkOptions.FromConfiguration(configuration));
    }
}
