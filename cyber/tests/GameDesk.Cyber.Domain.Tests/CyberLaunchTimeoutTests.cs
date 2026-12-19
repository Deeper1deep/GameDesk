using GameDesk.Cyber.Domain.Launching;
using Xunit;

namespace GameDesk.Cyber.Domain.Tests;

public sealed class CyberLaunchTimeoutTests
{
    [Fact]
    public void SharedLaunchTimeoutIsFortyFiveSeconds()
    {
        Assert.Equal(TimeSpan.FromSeconds(45), CyberLaunchTimeout.Default);
    }
}
