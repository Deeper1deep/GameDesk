namespace GameDesk.Cyber.Agent.Services;

public static class SessionCleanupGracePolicy
{
    public static bool ShouldDeferCleanup(long? graceRemainingMilliseconds) =>
        graceRemainingMilliseconds is > 0;
}
