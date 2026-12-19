using System.Data;
using GameDesk.Cyber.Domain.Billing;
using GameDesk.Cyber.Domain.Sessions;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Services;

public enum SessionServiceError
{
    NotFound,
    DeviceUnavailable,
    AlreadyActive,
    InvalidState,
    PricingNotConfigured,
    ShiftNotOpen,
    InvalidRequest
}

public sealed class SessionServiceException(SessionServiceError error, string message) : Exception(message)
{
    public SessionServiceError Error { get; } = error;
}

public sealed record CyberPricingView(
    long HourlyRateMinor,
    long MinimumChargeMinor,
    long RoundingBucketMilliseconds,
    string RoundingMode,
    DateTimeOffset UpdatedAtUtc,
    bool IsConfigured);

public sealed record CyberAgentSessionSnapshot(
    CyberSessionView? Session,
    bool CleanupRequired,
    long? ExtensionGraceRemainingMilliseconds);

public sealed record CyberSessionView(
    Guid SessionId,
    Guid DeviceId,
    string DeviceName,
    string? CustomerName,
    string Status,
    DateTimeOffset StartedAtUtc,
    DateTimeOffset? EndedAtUtc,
    long ActiveMilliseconds,
    long EstimatedPlayChargeMinor,
    long HourlyRateMinor,
    long? PlannedDurationMilliseconds,
    long ExtraPurchasedMilliseconds,
    long? ExtraTimeRemainingMilliseconds,
    long? RemainingMilliseconds);

public sealed class CyberSessionService(
    CyberDbContext database,
    ITimeSource timeSource,
    TimeProvider timeProvider)
{
    private static readonly TimeSpan AgentOfflinePauseThreshold = TimeSpan.FromMinutes(5);

    /// <summary>
    /// Pauses running sessions after their device has stopped sending heartbeats.
    /// The clock is frozen at the last received heartbeat, so the outage itself is
    /// never included in billable active time.
    /// </summary>
    public async Task<int> PauseSessionsForOfflineDevicesAsync(CancellationToken cancellationToken)
    {
        var now = timeProvider.GetUtcNow();
        var threshold = now - AgentOfflinePauseThreshold;
        var candidates = await database.Sessions
            .Include(x => x.Device)
            .Where(x => x.Status == CyberSessionStatus.Running &&
                        x.Device.Status == CyberDeviceStatus.Offline)
            .ToListAsync(cancellationToken);

        var paused = 0;
        foreach (var session in candidates)
        {
            var lastSeen = session.Device.LastSeenAtUtc;
            if (lastSeen is null || lastSeen.Value > threshold)
                continue;

            var outage = now - lastSeen.Value;
            var outageMilliseconds = Math.Max(0L, checked((long)outage.TotalMilliseconds));
            var pauseTime = new OfflinePauseTimeSource(
                lastSeen.Value.ToUnixTimeMilliseconds(),
                checked(timeSource.MonotonicMilliseconds - outageMilliseconds),
                timeSource.BootId);
            var next = SessionClock.Pause(ToClockState(session), pauseTime);
            ApplyClockState(session, next);

            database.SessionEvents.Add(new CyberSessionEvent
            {
                SessionId = session.Id,
                EventType = "AgentOfflinePaused",
                IdempotencyKey = $"{session.Id:N}:agent-offline:{lastSeen.Value.ToUnixTimeMilliseconds()}",
                ActorUserId = null,
                OccurredAtUtc = now,
                AccumulatedActiveMilliseconds = next.AccumulatedMilliseconds
            });
            paused++;
        }

        if (paused > 0)
            await database.SaveChangesAsync(cancellationToken);
        return paused;
    }

    private sealed record OfflinePauseTimeSource(
        long WallMilliseconds,
        long MonotonicMilliseconds,
        long BootId) : ITimeSource;

    public async Task<CyberPricingView> GetPricingAsync(CancellationToken cancellationToken)
    {
        var settings = await database.PricingSettings.AsNoTracking()
            .SingleOrDefaultAsync(x => x.Id == 1, cancellationToken);
        if (settings is null)
            throw new InvalidOperationException("Cyber pricing settings have not been initialized.");
        return ToPricingView(settings);
    }

    public async Task<CyberPricingView> UpdatePricingAsync(
        long hourlyRateMinor,
        long minimumChargeMinor,
        long roundingBucketMilliseconds,
        string roundingMode,
        CancellationToken cancellationToken)
    {
        if (hourlyRateMinor <= 0 || minimumChargeMinor < 0 ||
            roundingBucketMilliseconds is < 1_000 or > 3_600_000 ||
            !Enum.TryParse<BucketMode>(roundingMode, true, out var mode))
            throw new SessionServiceException(SessionServiceError.InvalidRequest, "Pricing values are invalid.");

        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);
        var settings = await database.PricingSettings.SingleOrDefaultAsync(x => x.Id == 1, cancellationToken);
        if (settings is null)
        {
            settings = new CyberPricingSettings { Id = 1 };
            database.PricingSettings.Add(settings);
        }

        settings.HourlyRateMinor = hourlyRateMinor;
        settings.MinimumChargeMinor = minimumChargeMinor;
        settings.RoundingBucketMilliseconds = roundingBucketMilliseconds;
        settings.RoundingMode = mode.ToString();
        settings.UpdatedAtUtc = timeProvider.GetUtcNow();

        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return ToPricingView(settings);
    }

    public async Task<IReadOnlyList<CyberSessionView>> GetOpenSessionsAsync(CancellationToken cancellationToken)
    {
        var sessions = await database.Sessions.AsNoTracking().Include(x => x.Device)
            .Where(x => x.Status == CyberSessionStatus.Running || x.Status == CyberSessionStatus.Paused)
            .ToListAsync(cancellationToken);
        return sessions.OrderBy(x => x.StartedAtUtc).Select(ToView).ToList();
    }

    public async Task<CyberSessionView?> GetSessionAsync(Guid sessionId, CancellationToken cancellationToken)
    {
        var session = await database.Sessions.AsNoTracking().Include(x => x.Device)
            .SingleOrDefaultAsync(x => x.Id == sessionId, cancellationToken);
        return session is null ? null : ToView(session);
    }

    public async Task<CyberSessionView?> GetOpenSessionForDeviceAsync(
        Guid deviceId,
        CancellationToken cancellationToken)
    {
        var session = await database.Sessions.AsNoTracking().Include(x => x.Device)
            .SingleOrDefaultAsync(
                x => x.DeviceId == deviceId &&
                     (x.Status == CyberSessionStatus.Running || x.Status == CyberSessionStatus.Paused),
                cancellationToken);
        return session is null ? null : ToView(session);
    }

    public async Task<CyberAgentSessionSnapshot> GetAgentSessionSnapshotAsync(
        Guid deviceId,
        CancellationToken cancellationToken)
    {
        var session = await GetOpenSessionForDeviceAsync(deviceId, cancellationToken);
        var cleanupRequired = await database.Devices.AsNoTracking()
            .Where(x => x.Id == deviceId)
            .Select(x => x.SessionCleanupPending)
            .SingleOrDefaultAsync(cancellationToken);

        long? graceRemainingMilliseconds = null;
        if (session is null && cleanupRequired)
        {
            // SQLite cannot translate DateTimeOffset ordering. Materialize the
            // small per-device completed-session set, then compare timestamps in memory.
            var completedSessions = await database.Sessions.AsNoTracking()
                .Where(x => x.DeviceId == deviceId && x.Status == CyberSessionStatus.Completed)
                .Select(x => new { x.Id, x.EndedAtUtc })
                .ToListAsync(cancellationToken);
            var latestCompletedSessionId = completedSessions
                .OrderByDescending(x => x.EndedAtUtc)
                .Select(x => (Guid?)x.Id)
                .FirstOrDefault();
            var expiryEvents = latestCompletedSessionId is null
                ? []
                : await database.SessionEvents.AsNoTracking()
                    .Where(x => x.SessionId == latestCompletedSessionId.Value && x.EventType == "Expired")
                    .ToListAsync(cancellationToken);
            var latestExpiryUtc = expiryEvents
                .OrderByDescending(x => x.OccurredAtUtc)
                .Select(x => (DateTimeOffset?)x.OccurredAtUtc)
                .FirstOrDefault();

            if (latestExpiryUtc is not null)
            {
                var elapsedMilliseconds = (timeProvider.GetUtcNow() - latestExpiryUtc.Value).TotalMilliseconds;
                graceRemainingMilliseconds = elapsedMilliseconds < 0
                    ? 60_000
                    : Math.Max(0, 60_000 - (long)Math.Ceiling(elapsedMilliseconds));
            }
        }

        return new CyberAgentSessionSnapshot(session, cleanupRequired, graceRemainingMilliseconds);
    }

    public async Task<int> ExpireDueSessionsAsync(CancellationToken cancellationToken)
    {
        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);

        var candidates = await database.Sessions
            .Include(x => x.Device)
            .Include(x => x.Events)
            .Where(x =>
                (x.Status == CyberSessionStatus.Running &&
                 (x.PlannedDurationMilliseconds != null || x.ExtraPurchasedMilliseconds > 0)) ||
                x.Status == CyberSessionStatus.Paused)
            .ToListAsync(cancellationToken);

        var nowUtc = timeProvider.GetUtcNow();
        var expiredCount = 0;
        foreach (var session in candidates)
        {
            var currentState = ToClockState(session);
            var activeMilliseconds = SessionClock.ActiveMilliseconds(currentState, timeSource);
            long billableMilliseconds;
            string eventType;
            string eventKey;

            if (session.Status == CyberSessionStatus.Paused)
            {
                var lastPauseTransition = session.Events
                    .Where(x => x.EventType is "Paused" or "Resumed")
                    .OrderByDescending(x => x.OccurredAtUtc)
                    .FirstOrDefault();
                if (lastPauseTransition?.EventType != "Paused" ||
                    nowUtc - lastPauseTransition.OccurredAtUtc < TimeSpan.FromMinutes(30))
                    continue;

                // A paused customer who has left must not reserve a PC forever.
                // Finish from the frozen clock state: paused wall time is never billed.
                billableMilliseconds = activeMilliseconds;
                eventType = "AutoClosedAfterPause";
                eventKey = $"{session.Id:N}:auto-closed-after-pause";
                var pausedCompletedState = SessionClock.Finish(currentState, timeSource);
                ApplyClockState(session, pausedCompletedState);
            }
            else
            {
                var baseLimit = session.PlannedDurationMilliseconds ??
                                session.ExtensionBaseActiveMilliseconds;
                if (baseLimit is null || session.ExtraPurchasedMilliseconds <= 0 &&
                    session.PlannedDurationMilliseconds is null)
                    continue;

                var effectiveLimit = checked(baseLimit.Value + session.ExtraPurchasedMilliseconds);
                // Expire at the purchased limit. The extension endpoint can revive
                // an automatically expired session during its short grace window.
                if (effectiveLimit <= 0 || activeMilliseconds < effectiveLimit)
                    continue;

                // Cap billing at the effective purchased limit, not the original plan.
                billableMilliseconds = effectiveLimit;
                eventType = "Expired";
                eventKey = $"{session.Id:N}:expired:{Guid.NewGuid():N}";
                var completedState = new SessionClockState(
                    SessionStatus.Completed,
                    currentState.StartedAtWallMilliseconds,
                    billableMilliseconds,
                    null,
                    timeSource.WallMilliseconds);
                ApplyClockState(session, completedState);
            }

            var finalCharge = CalculateCharge(session, billableMilliseconds).Minor;
            session.FinalPlayChargeMinor = finalCharge;
            session.CustomerName = null;
            MarkSessionCleanupPending(session.Device, nowUtc);

            if (session.Device.Status == CyberDeviceStatus.Busy)
                session.Device.Status = CyberDeviceStatus.Online;

            database.SessionEvents.Add(new CyberSessionEvent
            {
                SessionId = session.Id,
                EventType = eventType,
                IdempotencyKey = eventKey,
                ActorUserId = null,
                OccurredAtUtc = nowUtc,
                AccumulatedActiveMilliseconds = billableMilliseconds,
                ChargeMinor = finalCharge
            });

            expiredCount++;
        }

        if (expiredCount > 0)
            await database.SaveChangesAsync(cancellationToken);

        await transaction.CommitAsync(cancellationToken);
        return expiredCount;
    }

    public Task<CyberSessionView> StartAsync(
        Guid deviceId, string? customerName, long? plannedDurationMilliseconds,
        Guid idempotencyKey, Guid actorUserId, CancellationToken cancellationToken) =>
        StartAsync(deviceId, customerName, null, plannedDurationMilliseconds,
            idempotencyKey, actorUserId, cancellationToken);

    public async Task<CyberSessionView> StartAsync(
        Guid deviceId,
        string? customerName,
        string? customerPhoneNumber,
        long? plannedDurationMilliseconds,
        Guid idempotencyKey,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        if (deviceId == Guid.Empty || idempotencyKey == Guid.Empty ||
            (plannedDurationMilliseconds is <= 0 or > 86_400_000) ||
            customerName?.Trim().Length > 120 || customerPhoneNumber?.Trim().Length > 40)
            throw new SessionServiceException(SessionServiceError.InvalidRequest, "Session start request is invalid.");

        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);

        var key = idempotencyKey.ToString("D");
        var replay = await database.Sessions.Include(x => x.Device)
            .SingleOrDefaultAsync(x => x.DeviceId == deviceId && x.IdempotencyKey == key, cancellationToken);
        if (replay is not null)
        {
            await transaction.CommitAsync(cancellationToken);
            return ToView(replay);
        }

        var pricing = await database.PricingSettings.SingleOrDefaultAsync(x => x.Id == 1, cancellationToken);
        if (pricing is null || pricing.HourlyRateMinor <= 0)
            throw new SessionServiceException(SessionServiceError.PricingNotConfigured, "Configure an hourly rate before starting sessions.");

        var device = await database.Devices.SingleOrDefaultAsync(
            x => x.Id == deviceId && x.IsEnabled, cancellationToken);
        if (device is null)
            throw new SessionServiceException(SessionServiceError.NotFound, "Device was not found.");
        if (device.Status != CyberDeviceStatus.Online)
            throw new SessionServiceException(SessionServiceError.DeviceUnavailable, "Device is not online and available.");
        if (device.SessionCleanupPending)
            throw new SessionServiceException(SessionServiceError.DeviceUnavailable, "This PC is waiting for customer session data cleanup.");

        var downloadingLeases = await database.GameDeployments.AsNoTracking()
            .Where(x => x.DeviceId == deviceId &&
                        x.Status == CyberGameDeploymentStatus.Downloading)
            .Select(x => x.LeaseExpiresAtUtc)
            .ToListAsync(cancellationToken);
        var deploymentInProgress = downloadingLeases.Any(
            lease => lease is not null && lease > timeProvider.GetUtcNow());
        if (deploymentInProgress)
            throw new SessionServiceException(SessionServiceError.DeviceUnavailable, "A game update is being installed on this PC.");

        var activeExists = await database.Sessions.AnyAsync(
            x => x.DeviceId == deviceId &&
                 (x.Status == CyberSessionStatus.Running || x.Status == CyberSessionStatus.Paused),
            cancellationToken);
        if (activeExists)
            throw new SessionServiceException(SessionServiceError.AlreadyActive, "This device already has an active session.");

        var shift = await database.Shifts.SingleOrDefaultAsync(
            x => x.OpenShiftKey == 1, cancellationToken);
        if (shift is null)
            throw new SessionServiceException(
                SessionServiceError.ShiftNotOpen,
                "Open a cashier shift before starting a customer session.");

        if (!Enum.TryParse<BucketMode>(pricing.RoundingMode, true, out var bucketMode))
            throw new InvalidOperationException("Stored pricing rounding mode is invalid.");

        var initialClock = SessionClock.Start(timeSource);
        var mark = initialClock.RunningSince ?? throw new InvalidOperationException("Session clock did not create a running mark.");

        var normalizedCustomerName = customerName?.Trim();
        var normalizedPhone = customerPhoneNumber?.Trim() ?? string.Empty;
        CyberCustomer? customer = null;
        if (!string.IsNullOrWhiteSpace(normalizedCustomerName))
        {
            var normalizedName = normalizedCustomerName.ToUpperInvariant();
            customer = await database.Customers
                .Where(x => x.NormalizedName == normalizedName &&
                    (string.IsNullOrEmpty(normalizedPhone) || x.NormalizedPhoneNumber == normalizedPhone))
                .OrderByDescending(x => x.LastSeenAtUtc)
                .FirstOrDefaultAsync(cancellationToken);
            if (customer is null)
            {
                customer = new CyberCustomer
                {
                    Name = normalizedCustomerName,
                    NormalizedName = normalizedName,
                    PhoneNumber = string.IsNullOrWhiteSpace(normalizedPhone) ? null : normalizedPhone,
                    NormalizedPhoneNumber = normalizedPhone,
                    CreatedAtUtc = timeProvider.GetUtcNow(),
                    LastSeenAtUtc = timeProvider.GetUtcNow()
                };
                database.Customers.Add(customer);
            }
            else
            {
                customer.Name = normalizedCustomerName;
                if (!string.IsNullOrWhiteSpace(normalizedPhone))
                {
                    customer.PhoneNumber = normalizedPhone;
                    customer.NormalizedPhoneNumber = normalizedPhone;
                }
                customer.LastSeenAtUtc = timeProvider.GetUtcNow();
            }
        }

        var session = new CyberSession
        {
            DeviceId = deviceId,
            ShiftId = shift.Id,
            CustomerId = customer?.Id,
            Customer = customer,
            CustomerName = normalizedCustomerName,
            Status = CyberSessionStatus.Running,
            StartedAtUtc = DateTimeOffset.FromUnixTimeMilliseconds(initialClock.StartedAtWallMilliseconds),
            AccumulatedActiveMilliseconds = initialClock.AccumulatedMilliseconds,
            RunningSinceWallMilliseconds = mark.WallMilliseconds,
            RunningSinceMonotonicMilliseconds = mark.MonotonicMilliseconds,
            RunningSinceBootId = mark.BootId,
            HourlyRateMinor = pricing.HourlyRateMinor,
            MinimumChargeMinor = pricing.MinimumChargeMinor,
            RoundingBucketMilliseconds = pricing.RoundingBucketMilliseconds,
            RoundingMode = bucketMode.ToString(),
            PlannedDurationMilliseconds = plannedDurationMilliseconds,
            IdempotencyKey = key
        };

        database.Sessions.Add(session);
        database.SessionEvents.Add(new CyberSessionEvent
        {
            SessionId = session.Id,
            EventType = "Started",
            IdempotencyKey = $"{deviceId:N}:start:{idempotencyKey:N}",
            ActorUserId = actorUserId,
            OccurredAtUtc = timeProvider.GetUtcNow(),
            AccumulatedActiveMilliseconds = 0
        });
        device.Status = CyberDeviceStatus.Busy;

        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        session.Device = device;
        return ToView(session);
    }

    public Task<CyberSessionView> PauseAsync(Guid sessionId, Guid key, Guid actor, CancellationToken ct) =>
        ApplyActionAsync("Paused", sessionId, key, actor, ct);

    public Task<CyberSessionView> ResumeAsync(Guid sessionId, Guid key, Guid actor, CancellationToken ct) =>
        ApplyActionAsync("Resumed", sessionId, key, actor, ct);

    public Task<CyberSessionView> EndAsync(Guid sessionId, Guid key, Guid actor, CancellationToken ct) =>
        ApplyActionAsync("Ended", sessionId, key, actor, ct);

    public async Task<CyberSessionView> ExtendAsync(
        Guid sessionId,
        long additionalDurationMilliseconds,
        Guid idempotencyKey,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        const long maximumAdditionalMilliseconds = 24L * 60 * 60 * 1000;
        const long maximumSessionMilliseconds = 7L * 24 * 60 * 60 * 1000;

        if (sessionId == Guid.Empty || idempotencyKey == Guid.Empty ||
            additionalDurationMilliseconds is < 60_000 or > maximumAdditionalMilliseconds ||
            additionalDurationMilliseconds % 60_000 != 0)
        {
            throw new SessionServiceException(
                SessionServiceError.InvalidRequest,
                "Additional time must be a whole number of minutes between 1 and 1440.");
        }

        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);

        var eventKey = $"{sessionId:N}:extend:{idempotencyKey:N}";
        var existingEvent = await database.SessionEvents.SingleOrDefaultAsync(
            x => x.IdempotencyKey == eventKey, cancellationToken);
        var session = await database.Sessions.Include(x => x.Device)
            .SingleOrDefaultAsync(x => x.Id == sessionId, cancellationToken);

        if (session is null)
            throw new SessionServiceException(SessionServiceError.NotFound, "Session was not found.");

        if (existingEvent is not null)
        {
            if (existingEvent.AddedDurationMilliseconds != additionalDurationMilliseconds)
            {
                throw new SessionServiceException(
                    SessionServiceError.InvalidRequest,
                    "This extension request key was already used with a different duration.");
            }

            await transaction.CommitAsync(cancellationToken);
            return ToView(session);
        }

        const long extensionGraceMilliseconds = 60_000;
        var renewingJustExpiredSession = false;
        long activeMilliseconds;
        if (session.Status is CyberSessionStatus.Running or CyberSessionStatus.Paused)
        {
            var state = ToClockState(session);
            activeMilliseconds = SessionClock.ActiveMilliseconds(state, timeSource);
        }
        else if (session.Status == CyberSessionStatus.Completed && session.Device.SessionCleanupPending)
        {
            var expiryEvents = await database.SessionEvents
                .Where(x => x.SessionId == session.Id && x.EventType == "Expired")
                .ToListAsync(cancellationToken);
            var expiryEvent = expiryEvents
                .OrderByDescending(x => x.OccurredAtUtc)
                .FirstOrDefault();
            var expiryAge = expiryEvent is null
                ? TimeSpan.MaxValue
                : timeProvider.GetUtcNow() - expiryEvent.OccurredAtUtc;
            if (expiryAge < TimeSpan.Zero || expiryAge > TimeSpan.FromMilliseconds(extensionGraceMilliseconds))
                throw new SessionServiceException(SessionServiceError.InvalidState, "This session has already ended and can no longer be extended.");

            // The expiry worker closes prepaid sessions at zero. A cashier can
            // renew one during the grace window, provided cleanup has not completed.
            renewingJustExpiredSession = true;
            activeMilliseconds = session.AccumulatedActiveMilliseconds;
        }
        else
        {
            throw new SessionServiceException(SessionServiceError.InvalidState, "This session has already ended and can no longer be extended.");
        }

        if (renewingJustExpiredSession)
        {
            session.Status = CyberSessionStatus.Running;
            session.EndedAtUtc = null;
            session.FinalPlayChargeMinor = null;
            session.RunningSinceWallMilliseconds = timeSource.WallMilliseconds;
            session.RunningSinceMonotonicMilliseconds = timeSource.MonotonicMilliseconds;
            session.RunningSinceBootId = timeSource.BootId;
            session.Device.SessionCleanupPending = false;
            session.Device.SessionCleanupPendingSinceUtc = null;
            session.Device.SessionCleanupStalledAtUtc = null;
            session.Device.SessionCleanupLastError = null;
            session.Device.SessionCleanupOverrideAtUtc = null;
            session.Device.SessionCleanupOverrideReason = null;
            if (session.Device.Status == CyberDeviceStatus.Online)
                session.Device.Status = CyberDeviceStatus.Busy;
        }
        if (session.PlannedDurationMilliseconds is null &&
            session.ExtraPurchasedMilliseconds == 0 &&
            session.ExtensionBaseActiveMilliseconds is null)
        {
            // An open-ended session keeps its open-ended base. Additional time is
            // measured from this captured active-time point rather than converting
            // PlannedDurationMilliseconds from null to a fixed cap.
            session.ExtensionBaseActiveMilliseconds = activeMilliseconds;
        }

        var extensionBase = session.PlannedDurationMilliseconds ??
                            session.ExtensionBaseActiveMilliseconds ??
                            activeMilliseconds;
        var currentEffectiveLimit = checked(extensionBase + session.ExtraPurchasedMilliseconds);

        // If the customer requests more time just after reaching zero, grant the
        // full purchased duration from the request point. Preserve the elapsed
        // overrun in the extension accounting rather than consuming the new time.
        var elapsedBeyondLimit = Math.Max(0, activeMilliseconds - currentEffectiveLimit);
        var totalExtraMilliseconds = checked(
            session.ExtraPurchasedMilliseconds + elapsedBeyondLimit + additionalDurationMilliseconds);
        var newEffectiveLimit = checked(extensionBase + totalExtraMilliseconds);
        if (newEffectiveLimit > maximumSessionMilliseconds)
        {
            throw new SessionServiceException(
                SessionServiceError.InvalidRequest,
                "A session cannot be extended beyond seven days of active time.");
        }

        session.ExtraPurchasedMilliseconds = totalExtraMilliseconds;
        database.SessionEvents.Add(new CyberSessionEvent
        {
            SessionId = session.Id,
            EventType = "Extended",
            IdempotencyKey = eventKey,
            ActorUserId = actorUserId,
            OccurredAtUtc = timeProvider.GetUtcNow(),
            AccumulatedActiveMilliseconds = activeMilliseconds,
            AddedDurationMilliseconds = additionalDurationMilliseconds
        });

        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return ToView(session);
    }

    private async Task<CyberSessionView> ApplyActionAsync(
        string action, Guid sessionId, Guid idempotencyKey, Guid actorUserId, CancellationToken cancellationToken)
    {
        if (sessionId == Guid.Empty || idempotencyKey == Guid.Empty)
            throw new SessionServiceException(SessionServiceError.InvalidRequest, "Session action request is invalid.");

        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);

        var eventKey = $"{sessionId:N}:{action.ToLowerInvariant()}:{idempotencyKey:N}";
        var replay = await database.SessionEvents.AnyAsync(x => x.IdempotencyKey == eventKey, cancellationToken);
        var session = await database.Sessions.Include(x => x.Device)
            .SingleOrDefaultAsync(x => x.Id == sessionId, cancellationToken);
        if (session is null)
            throw new SessionServiceException(SessionServiceError.NotFound, "Session was not found.");

        if (replay)
        {
            await transaction.CommitAsync(cancellationToken);
            return ToView(session);
        }

        var state = ToClockState(session);
        SessionClockState next;
        long? chargeMinor = null;

        switch (action)
        {
            case "Paused":
                if (state.Status != SessionStatus.Running)
                    throw new SessionServiceException(SessionServiceError.InvalidState, "Only a running session can be paused.");
                next = SessionClock.Pause(state, timeSource);
                session.Status = CyberSessionStatus.Paused;
                break;
            case "Resumed":
                if (state.Status != SessionStatus.Paused)
                    throw new SessionServiceException(SessionServiceError.InvalidState, "Only a paused session can be resumed.");
                next = SessionClock.Resume(state, timeSource);
                session.Status = CyberSessionStatus.Running;
                session.LastResumedAtUtc = DateTimeOffset.FromUnixTimeMilliseconds(timeSource.WallMilliseconds);
                break;
            case "Ended":
                if (state.Status is not (SessionStatus.Running or SessionStatus.Paused))
                    throw new SessionServiceException(SessionServiceError.InvalidState, "Session is already finished.");
                next = SessionClock.Finish(state, timeSource);
                chargeMinor = CalculateCharge(session, next.AccumulatedMilliseconds).Minor;
                session.Status = CyberSessionStatus.Completed;
                session.FinalPlayChargeMinor = chargeMinor;
                // Retain accounting history without retaining the customer label after checkout.
                session.CustomerName = null;
                MarkSessionCleanupPending(session.Device, timeProvider.GetUtcNow());
                if (session.Device.Status != CyberDeviceStatus.Maintenance)
                    session.Device.Status = CyberDeviceStatus.Online;
                break;
            default:
                throw new InvalidOperationException($"Unknown session action '{action}'.");
        }

        ApplyClockState(session, next);
        database.SessionEvents.Add(new CyberSessionEvent
        {
            SessionId = session.Id,
            EventType = action,
            IdempotencyKey = eventKey,
            ActorUserId = actorUserId,
            OccurredAtUtc = timeProvider.GetUtcNow(),
            AccumulatedActiveMilliseconds = next.AccumulatedMilliseconds,
            ChargeMinor = chargeMinor
        });

        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return ToView(session);
    }

    private static void MarkSessionCleanupPending(CyberDevice device, DateTimeOffset now)
    {
        device.SessionCleanupPending = true;
        device.SessionCleanupPendingSinceUtc ??= now;
        device.SessionCleanupStalledAtUtc = null;
        device.SessionCleanupLastError = null;
        device.SessionCleanupOverrideAtUtc = null;
        device.SessionCleanupOverrideReason = null;
    }

    private CyberSessionView ToView(CyberSession session)
    {
        var state = ToClockState(session);
        var active = SessionClock.ActiveMilliseconds(state, timeSource);
        var charge = session.FinalPlayChargeMinor ?? CalculateCharge(session, active).Minor;
        var extensionBase = session.PlannedDurationMilliseconds ??
                            session.ExtensionBaseActiveMilliseconds;
        var effectiveLimit = extensionBase is null
            ? (long?)null
            : checked(extensionBase.Value + session.ExtraPurchasedMilliseconds);
        var remaining = effectiveLimit is null
            ? (long?)null
            : Math.Max(0, effectiveLimit.Value - active);
        var extraRemaining = session.ExtraPurchasedMilliseconds <= 0 || extensionBase is null
            ? (long?)null
            : Math.Max(0, checked(extensionBase.Value + session.ExtraPurchasedMilliseconds - active));
        return new CyberSessionView(
            session.Id, session.DeviceId, session.Device.DisplayName, session.CustomerName,
            session.Status.ToString(), session.StartedAtUtc, session.EndedAtUtc,
            active, charge, session.HourlyRateMinor, session.PlannedDurationMilliseconds,
            session.ExtraPurchasedMilliseconds, extraRemaining, remaining);
    }

    private static SessionClockState ToClockState(CyberSession session)
    {
        var status = session.Status switch
        {
            CyberSessionStatus.Running => SessionStatus.Running,
            CyberSessionStatus.Paused => SessionStatus.Paused,
            CyberSessionStatus.Completed or CyberSessionStatus.Cancelled => SessionStatus.Completed,
            _ => throw new InvalidOperationException("Unknown persisted session status.")
        };

        ClockMark? mark = null;
        if (status == SessionStatus.Running)
        {
            if (session.RunningSinceWallMilliseconds is null ||
                session.RunningSinceMonotonicMilliseconds is null ||
                session.RunningSinceBootId is null)
                throw new InvalidOperationException("Running session clock checkpoint is incomplete.");

            mark = new ClockMark(
                session.RunningSinceWallMilliseconds.Value,
                session.RunningSinceMonotonicMilliseconds.Value,
                session.RunningSinceBootId.Value);
        }

        var endedAt = status == SessionStatus.Completed
            ? session.EndedAtUtc?.ToUnixTimeMilliseconds()
                ?? throw new InvalidOperationException("Completed session has no end timestamp.")
            : (long?)null;

        return new SessionClockState(
            status,
            session.StartedAtUtc.ToUnixTimeMilliseconds(),
            session.AccumulatedActiveMilliseconds,
            mark,
            endedAt);
    }

    private static void ApplyClockState(CyberSession session, SessionClockState state)
    {
        session.AccumulatedActiveMilliseconds = state.AccumulatedMilliseconds;
        if (state.Status == SessionStatus.Running && state.RunningSince is { } mark)
        {
            session.RunningSinceWallMilliseconds = mark.WallMilliseconds;
            session.RunningSinceMonotonicMilliseconds = mark.MonotonicMilliseconds;
            session.RunningSinceBootId = mark.BootId;
            session.EndedAtUtc = null;
            session.Status = CyberSessionStatus.Running;
            return;
        }

        session.RunningSinceWallMilliseconds = null;
        session.RunningSinceMonotonicMilliseconds = null;
        session.RunningSinceBootId = null;

        if (state.Status == SessionStatus.Completed)
        {
            session.EndedAtUtc = DateTimeOffset.FromUnixTimeMilliseconds(
                state.EndedAtWallMilliseconds ?? throw new InvalidOperationException("Completed clock state has no end time."));
            session.Status = CyberSessionStatus.Completed;
        }
        else
        {
            session.EndedAtUtc = null;
            session.Status = CyberSessionStatus.Paused;
        }
    }

    private static Money CalculateCharge(CyberSession session, long activeMilliseconds)
    {
        var mode = Enum.Parse<BucketMode>(session.RoundingMode, true);
        var config = new PricingConfig(
            new Money(session.HourlyRateMinor),
            new RoundingPolicy(session.RoundingBucketMilliseconds, mode),
            new Money(session.MinimumChargeMinor));
        return BillingEngine.SessionCharge(activeMilliseconds, config);
    }

    private static CyberPricingView ToPricingView(CyberPricingSettings settings) =>
        new(settings.HourlyRateMinor, settings.MinimumChargeMinor,
            settings.RoundingBucketMilliseconds, settings.RoundingMode, settings.UpdatedAtUtc,
            settings.HourlyRateMinor > 0);
}