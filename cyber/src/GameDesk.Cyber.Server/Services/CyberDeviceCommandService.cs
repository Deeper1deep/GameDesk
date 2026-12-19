using System.Security.Cryptography;
using System.Text;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Security;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Services;

public enum CyberCommandError
{
    NotFound,
    DeviceUnavailable,
    DeviceBusy,
    InvalidCommand,
    InvalidRequest,
    InvalidState
}

public sealed class CyberCommandException(CyberCommandError error, string message) : Exception(message)
{
    public CyberCommandError Error { get; } = error;
}

public sealed record QueueCyberCommandRequest(string CommandType, Guid IdempotencyKey);

public sealed record CyberDeviceCommandView(
    Guid CommandId,
    Guid DeviceId,
    string CommandType,
    string Status,
    DateTimeOffset CreatedAtUtc,
    DateTimeOffset ExpiresAtUtc,
    DateTimeOffset? CompletedAtUtc,
    int AttemptCount,
    string? ResultCode,
    string? ResultMessage);

public sealed record AgentCyberCommand(
    Guid CommandId,
    string CommandType,
    string PayloadJson,
    DateTimeOffset ExpiresAtUtc,
    int AttemptCount);

public sealed record CompleteCyberCommandRequest(
    bool Succeeded,
    string ResultCode,
    string? ResultMessage);

public sealed class CyberDeviceCommandService(CyberDbContext database, TimeProvider timeProvider)
{
    private static readonly TimeSpan CommandLifetime = TimeSpan.FromMinutes(2);
    private static readonly TimeSpan LeaseLifetime = TimeSpan.FromSeconds(20);
    private const int MaximumDeliveryAttempts = 5;

    public async Task<CyberDeviceCommandView> QueueAsync(
        Guid deviceId,
        QueueCyberCommandRequest request,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        var commandType = NormalizeCommandType(request.CommandType);
        if (request.IdempotencyKey == Guid.Empty || deviceId == Guid.Empty)
            throw new CyberCommandException(CyberCommandError.InvalidRequest, "A device and idempotency key are required.");

        await using var transaction = await database.Database.BeginTransactionAsync(
            System.Data.IsolationLevel.Serializable, cancellationToken);

        var replay = await database.DeviceCommands.SingleOrDefaultAsync(
            x => x.IdempotencyKey == request.IdempotencyKey, cancellationToken);
        if (replay is not null)
        {
            if (replay.DeviceId != deviceId || replay.CommandType != commandType)
                throw new CyberCommandException(CyberCommandError.InvalidRequest, "The idempotency key was already used for another command.");
            await transaction.CommitAsync(cancellationToken);
            return ToView(replay);
        }

        var device = await database.Devices.SingleOrDefaultAsync(
            x => x.Id == deviceId && x.IsEnabled, cancellationToken);
        if (device is null)
            throw new CyberCommandException(CyberCommandError.NotFound, "Device was not found or has been disabled.");

        if (device.Status is not (CyberDeviceStatus.Online or CyberDeviceStatus.Busy))
            throw new CyberCommandException(CyberCommandError.DeviceUnavailable, "The device must be online before it can receive commands.");

        if (commandType is "Restart" or "Shutdown" && device.Status == CyberDeviceStatus.Busy)
            throw new CyberCommandException(CyberCommandError.DeviceBusy, "End the active session before restarting or shutting down this PC.");

        var now = timeProvider.GetUtcNow();
        var command = new CyberDeviceCommand
        {
            DeviceId = device.Id,
            CreatedByUserId = actorUserId,
            CommandType = commandType,
            PayloadJson = "{}",
            IdempotencyKey = request.IdempotencyKey,
            Status = CyberDeviceCommandStatus.Pending,
            CreatedAtUtc = now,
            ExpiresAtUtc = now.Add(CommandLifetime)
        };

        database.DeviceCommands.Add(command);
        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return ToView(command);
    }

    public async Task<(bool Authorized, AgentCyberCommand? Command)> ClaimNextAsync(
        string? deviceCredential,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(deviceCredential))
            return (false, null);

        var credentialHash = CyberTokenHash.Hash(deviceCredential);
        var device = await database.Devices.SingleOrDefaultAsync(
            x => x.CredentialHash == credentialHash && x.IsEnabled,
            cancellationToken);
        if (device is null)
            return (false, null);

        await using var transaction = await database.Database.BeginTransactionAsync(
            System.Data.IsolationLevel.Serializable, cancellationToken);

        var now = timeProvider.GetUtcNow();
        var candidates = await database.DeviceCommands
            .Where(x => x.DeviceId == device.Id &&
                        (x.Status == CyberDeviceCommandStatus.Pending ||
                         x.Status == CyberDeviceCommandStatus.Leased))
            .ToListAsync(cancellationToken);

        // SQLite stores DateTimeOffset as TEXT and cannot reliably translate
        // chronological ordering for it. Pending command sets are small, so sort in memory.
        candidates = candidates.OrderBy(x => x.CreatedAtUtc).ToList();

        var changed = false;
        foreach (var candidate in candidates.Where(x => x.ExpiresAtUtc <= now))
        {
            candidate.Status = CyberDeviceCommandStatus.Expired;
            candidate.ResultCode = "command-expired";
            candidate.ResultMessage = "The command expired before it was delivered.";
            changed = true;
        }

        var command = candidates.FirstOrDefault(x =>
            x.ExpiresAtUtc > now &&
            (x.Status == CyberDeviceCommandStatus.Pending ||
             (x.Status == CyberDeviceCommandStatus.Leased &&
              (x.LeaseExpiresAtUtc is null || x.LeaseExpiresAtUtc <= now))));

        if (command is null)
        {
            if (changed)
                await database.SaveChangesAsync(cancellationToken);
            await transaction.CommitAsync(cancellationToken);
            return (true, null);
        }

        if (command.AttemptCount >= MaximumDeliveryAttempts)
        {
            command.Status = CyberDeviceCommandStatus.Failed;
            command.CompletedAtUtc = now;
            command.ResultCode = "delivery-attempts-exceeded";
            command.ResultMessage = "The Agent did not acknowledge the command in time.";
            await database.SaveChangesAsync(cancellationToken);
            await transaction.CommitAsync(cancellationToken);
            return (true, null);
        }

        command.Status = CyberDeviceCommandStatus.Leased;
        command.ClaimedAtUtc = now;
        command.LeaseExpiresAtUtc = now.Add(LeaseLifetime);
        command.AttemptCount++;

        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);

        return (true, new AgentCyberCommand(
            command.Id,
            command.CommandType,
            command.PayloadJson,
            command.ExpiresAtUtc,
            command.AttemptCount));
    }

    public async Task<bool> CompleteAsync(
        string? deviceCredential,
        Guid commandId,
        CompleteCyberCommandRequest request,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(deviceCredential) || commandId == Guid.Empty ||
            !ValidResultText(request.ResultCode, 64) ||
            (request.ResultMessage?.Length > 256))
            return false;

        var credentialHash = CyberTokenHash.Hash(deviceCredential);
        var device = await database.Devices.SingleOrDefaultAsync(
            x => x.CredentialHash == credentialHash && x.IsEnabled,
            cancellationToken);
        if (device is null)
            return false;

        await using var transaction = await database.Database.BeginTransactionAsync(
            System.Data.IsolationLevel.Serializable, cancellationToken);

        var command = await database.DeviceCommands.SingleOrDefaultAsync(
            x => x.Id == commandId && x.DeviceId == device.Id,
            cancellationToken);
        if (command is null)
            return false;

        if (command.Status is CyberDeviceCommandStatus.Completed or CyberDeviceCommandStatus.Failed)
        {
            await transaction.CommitAsync(cancellationToken);
            return true;
        }

        var now = timeProvider.GetUtcNow();
        if (command.Status != CyberDeviceCommandStatus.Leased ||
            command.ExpiresAtUtc <= now ||
            command.LeaseExpiresAtUtc is { } leaseExpiresAtUtc && leaseExpiresAtUtc <= now)
            return false;
        command.Status = request.Succeeded
            ? CyberDeviceCommandStatus.Completed
            : CyberDeviceCommandStatus.Failed;
        command.CompletedAtUtc = now;
        command.ResultCode = request.ResultCode.Trim();
        command.ResultMessage = request.ResultMessage?.Trim();

        var payloadHash = Convert.ToHexString(
            SHA256.HashData(Encoding.UTF8.GetBytes(command.PayloadJson)));

        database.CommandReceipts.Add(new CyberCommandReceipt
        {
            CommandId = command.Id,
            DeviceId = command.DeviceId,
            CommandType = command.CommandType,
            PayloadSha256 = payloadHash,
            Status = command.Status.ToString(),
            ReceivedAtUtc = command.ClaimedAtUtc ?? now,
            CompletedAtUtc = now,
            ResultCode = command.ResultCode
        });

        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return true;
    }

    public async Task<IReadOnlyList<CyberDeviceCommandView>> GetRecentAsync(
        Guid deviceId,
        CancellationToken cancellationToken)
    {
        var commands = await database.DeviceCommands.AsNoTracking()
            .Where(x => x.DeviceId == deviceId)
            .ToListAsync(cancellationToken);

        return commands
            .OrderByDescending(x => x.CreatedAtUtc)
            .Take(20)
            .Select(ToView)
            .ToList();
    }

    private static string NormalizeCommandType(string? value) =>
        value?.Trim().ToUpperInvariant() switch
        {
            "RESTART" => "Restart",
            "SHUTDOWN" => "Shutdown",
            "CANCELSHUTDOWN" or "CANCEL-SHUTDOWN" => "CancelShutdown",
            "REQUESTHEALTH" or "REQUEST-HEALTH" => "RequestHealth",
            _ => throw new CyberCommandException(
                CyberCommandError.InvalidCommand,
                "Only Restart, Shutdown, CancelShutdown, and RequestHealth commands are allowed.")
        };

    private static bool ValidResultText(string? value, int maxLength) =>
        !string.IsNullOrWhiteSpace(value) &&
        value.Trim().Length <= maxLength &&
        !value.Any(char.IsControl);

    private static CyberDeviceCommandView ToView(CyberDeviceCommand command) =>
        new(
            command.Id,
            command.DeviceId,
            command.CommandType,
            command.Status.ToString(),
            command.CreatedAtUtc,
            command.ExpiresAtUtc,
            command.CompletedAtUtc,
            command.AttemptCount,
            command.ResultCode,
            command.ResultMessage);
}