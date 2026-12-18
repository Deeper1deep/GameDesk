using GameDesk.Cyber.Server;
using Xunit;

namespace GameDesk.Cyber.Server.Tests;

public sealed class CyberAgentCompatibilityTests
{
    [Fact]
    public void MatchingApiVersionIsAccepted()
    {
        Assert.True(CyberAgentCompatibility.IsApiVersionCompatible("1"));
    }

    [Theory]
    [InlineData("2")]
    [InlineData("0")]
    [InlineData("")]
    [InlineData(null)]
    public void MismatchedOrMissingApiVersionIsRejected(string? apiVersion)
    {
        Assert.False(CyberAgentCompatibility.IsApiVersionCompatible(apiVersion));
    }

    [Fact]
    public void ServerReportsItsAssemblyVersion()
    {
        Assert.Equal(typeof(CyberAgentCompatibility).Assembly.GetName().Version?.ToString(3),
            CyberAgentCompatibility.ServerVersion);
    }
}
