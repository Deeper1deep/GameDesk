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
    public void LegacyAgentWithoutNegotiationIsNotRejected()
    {
        Assert.False(CyberAgentCompatibility.ShouldRejectNegotiatedRequest(null, null));
        Assert.False(CyberAgentCompatibility.ShouldRejectNegotiatedRequest("1.0.0", null));
        Assert.False(CyberAgentCompatibility.ShouldRejectNegotiatedRequest(null, "2"));
    }

    [Fact]
    public void NegotiatedAgentWithUnsupportedApiIsRejected()
    {
        Assert.True(CyberAgentCompatibility.ShouldRejectNegotiatedRequest("2.0.0", "2"));
        Assert.False(CyberAgentCompatibility.ShouldRejectNegotiatedRequest("2.0.0", "1"));
    }

    [Fact]
    public void ServerAdvertisesSupportedAndMinimumApiVersions()
    {
        Assert.Equal("1", CyberAgentCompatibility.SupportedApiVersion);
        Assert.Equal("1", CyberAgentCompatibility.MinimumSupportedApiVersion);
        Assert.Equal("X-GameDesk-Supported-Api-Version", CyberAgentCompatibility.SupportedApiVersionHeader);
        Assert.Equal("X-GameDesk-Minimum-Api-Version", CyberAgentCompatibility.MinimumApiVersionHeader);
    }

    [Fact]
    public void ServerReportsItsAssemblyVersion()
    {
        Assert.Equal(typeof(CyberAgentCompatibility).Assembly.GetName().Version?.ToString(3),
            CyberAgentCompatibility.ServerVersion);
    }
}
