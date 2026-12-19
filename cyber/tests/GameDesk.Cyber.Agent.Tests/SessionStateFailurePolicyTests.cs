using System.Net;
using GameDesk.Cyber.Agent.Services;
using Xunit;

namespace GameDesk.Cyber.Agent.Tests;

public sealed class SessionStateFailurePolicyTests
{
    [Theory]
    [InlineData(1, 3)]
    [InlineData(5, 15)]
    [InlineData(6, 17)]
    public void ShortOutagePreservesGameAndProfile(int failures, int elapsedSeconds)
    {
        var action = SessionStateFailurePolicy.Decide(
            failures, TimeSpan.FromSeconds(elapsedSeconds), null);

        Assert.Equal(SessionStateFailureAction.Wait, action);
    }

    [Fact]
    public void SixFailuresAtEighteenSecondsStopsGameButKeepsProfile()
    {
        var action = SessionStateFailurePolicy.Decide(
            6, TimeSpan.FromSeconds(18), HttpStatusCode.ServiceUnavailable);

        Assert.Equal(SessionStateFailureAction.StopGameAndKeepProfile, action);
    }

    [Theory]
    [InlineData(300)]
    [InlineData(600)]
    public void FiveMinuteOutageEndsLocalSession(int elapsedSeconds)
    {
        var action = SessionStateFailurePolicy.Decide(
            100, TimeSpan.FromSeconds(elapsedSeconds), null);

        Assert.Equal(SessionStateFailureAction.EndLocalSession, action);
    }

    [Theory]
    [InlineData(HttpStatusCode.Unauthorized)]
    [InlineData(HttpStatusCode.Forbidden)]
    public void RevokedCredentialEndsLocalSessionImmediately(HttpStatusCode statusCode)
    {
        var action = SessionStateFailurePolicy.Decide(
            1, TimeSpan.FromSeconds(1), statusCode);

        Assert.Equal(SessionStateFailureAction.CredentialRevoked, action);
        Assert.Equal(TimeSpan.FromSeconds(15),
            SessionStateFailurePolicy.GetRetryDelay(1, action));
    }

    [Theory]
    [InlineData(30_000L, true)]
    [InlineData(1L, true)]
    [InlineData(0L, false)]
    [InlineData(null, false)]
    public void ExpiredSessionProfileCleanupWaitsForExtensionGrace(
        long? graceRemainingMilliseconds,
        bool expectedToDefer)
    {
        Assert.Equal(
            expectedToDefer,
            SessionCleanupGracePolicy.ShouldDeferCleanup(graceRemainingMilliseconds));
    }

    [Fact]
    public void RetryDelayUsesBoundedBackoffAfterGameIsStopped()
    {
        Assert.Equal(TimeSpan.FromSeconds(3),
            SessionStateFailurePolicy.GetRetryDelay(5, SessionStateFailureAction.Wait));
        Assert.Equal(TimeSpan.FromSeconds(5),
            SessionStateFailurePolicy.GetRetryDelay(6, SessionStateFailureAction.StopGameAndKeepProfile));
        Assert.Equal(TimeSpan.FromSeconds(10),
            SessionStateFailurePolicy.GetRetryDelay(16, SessionStateFailureAction.EndLocalSession));
        Assert.Equal(TimeSpan.FromSeconds(30),
            SessionStateFailurePolicy.GetRetryDelay(51, SessionStateFailureAction.EndLocalSession));
    }
}
