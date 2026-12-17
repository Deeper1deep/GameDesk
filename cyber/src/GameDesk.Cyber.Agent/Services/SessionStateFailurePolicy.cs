using System.Net;

namespace GameDesk.Cyber.Agent.Services;

public enum SessionStateFailureAction
{
    Wait,
    StopGameAndKeepProfile,
    EndLocalSession,
    CredentialRevoked
}

public static class SessionStateFailurePolicy
{
    public const int StopAfterConsecutiveFailures = 6;
    public static readonly TimeSpan StopThreshold = TimeSpan.FromSeconds(18);
    public static readonly TimeSpan CleanupThreshold = TimeSpan.FromMinutes(5);

    public static SessionStateFailureAction Decide(
        int consecutiveFailures,
        TimeSpan failureDuration,
        HttpStatusCode? statusCode)
    {
        if (statusCode is HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden)
            return SessionStateFailureAction.CredentialRevoked;

        if (consecutiveFailures < StopAfterConsecutiveFailures ||
            failureDuration < StopThreshold)
            return SessionStateFailureAction.Wait;

        return failureDuration >= CleanupThreshold
            ? SessionStateFailureAction.EndLocalSession
            : SessionStateFailureAction.StopGameAndKeepProfile;
    }

    public static TimeSpan GetRetryDelay(
        int consecutiveFailures,
        SessionStateFailureAction action)
    {
        if (action == SessionStateFailureAction.CredentialRevoked)
            return TimeSpan.FromSeconds(15);
        if (consecutiveFailures < StopAfterConsecutiveFailures)
            return TimeSpan.FromSeconds(3);
        if (consecutiveFailures < 16)
            return TimeSpan.FromSeconds(5);
        if (consecutiveFailures < 51)
            return TimeSpan.FromSeconds(10);
        return TimeSpan.FromSeconds(30);
    }
}
