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
    public void WatchdogDetectsUiProcessExitAndCanRecreateItsRunningSignal()
    {
        using (var firstInstance = LauncherInstanceGate.TryCreateUiRunningSignal(out var createdNew))
        {
            Assert.True(createdNew);
            Assert.NotNull(firstInstance);
            Assert.True(LauncherInstanceGate.IsUiRunning());
            using var duplicateInstance = LauncherInstanceGate.TryCreateUiRunningSignal(out var duplicateCreated);
            Assert.False(duplicateCreated);
            Assert.Null(duplicateInstance);
        }

        Assert.False(LauncherInstanceGate.IsUiRunning());
        using var restartedInstance = LauncherInstanceGate.TryCreateUiRunningSignal(out var restarted);
        Assert.True(restarted);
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
