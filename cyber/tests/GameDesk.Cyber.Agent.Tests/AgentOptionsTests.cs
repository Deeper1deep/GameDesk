using GameDesk.Cyber.Agent;
using Xunit;

namespace GameDesk.Cyber.Agent.Tests;

public sealed class AgentOptionsTests
{
    [Fact]
    public void FallbackServerUriUsesHttpsOnTheDefaultPortWhenServerUrlIsNotSet()
    {
        var options = new AgentOptions();

        var uri = options.GetServerUri();

        Assert.Equal("https://127.0.0.1:5180/", uri.AbsoluteUri);
    }

    [Fact]
    public void FallbackServerUriUsesHttpsOnTheConfiguredPort()
    {
        var options = new AgentOptions { LoopbackPort = 5197 };

        var uri = options.GetServerUri();

        Assert.Equal("https://127.0.0.1:5197/", uri.AbsoluteUri);
    }

    [Fact]
    public void ExplicitServerUrlTakesPrecedenceOverLoopbackPort()
    {
        var options = new AgentOptions
        {
            ServerUrl = "https://cyber.example.test:6200",
            LoopbackPort = 5197
        };

        var uri = options.GetServerUri();

        Assert.Equal("https://cyber.example.test:6200/", uri.AbsoluteUri);
    }
}
