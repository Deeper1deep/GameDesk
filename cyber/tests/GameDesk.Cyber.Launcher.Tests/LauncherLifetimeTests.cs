using GameDesk.Cyber.Launcher.Services;
using Xunit;

namespace GameDesk.Cyber.Launcher.Tests;

public sealed class LauncherLifetimeTests
{
    [Fact]
    public void ClosingLauncherWindowKeepsBackgroundProcessAlive()
    {
        Assert.True(LauncherLifetimePolicy.ShouldCancelWindowClose);
        Assert.True(LauncherInstanceGate.KeepRunningWhenWindowCloses);
    }

    [Fact]
    public void WatchdogDetectsUiProcessExitAndCanAcquireItsInstanceGateAgain()
    {
        using (var firstInstance = LauncherInstanceGate.TryAcquireUiMutex())
        {
            Assert.NotNull(firstInstance);
            Assert.True(LauncherInstanceGate.IsUiRunning());
            Assert.Null(LauncherInstanceGate.TryAcquireUiMutex());
        }

        Assert.False(LauncherInstanceGate.IsUiRunning());
        using var restartedInstance = LauncherInstanceGate.TryAcquireUiMutex();
        Assert.NotNull(restartedInstance);
    }

    [Theory]
    [InlineData(true, false, false, true)]
    [InlineData(true, true, false, false)]
    [InlineData(false, false, true, true)]
    [InlineData(false, false, false, false)]
    public void LauncherWindowReturnsForActiveSessionOrAfterGameExit(
        bool sessionActive,
        bool gameRunning,
        bool wasGameRunning,
        bool expectedVisible)
    {
        Assert.Equal(
            expectedVisible,
            LauncherLifetimePolicy.ShouldShowWindow(sessionActive, gameRunning, wasGameRunning));
    }
}
