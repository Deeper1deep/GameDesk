using System.Security.Cryptography;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Security;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Devices;

public sealed record DeviceEnrollmentRequest(
    string PairingCode,
    string DeviceCode,
    string DisplayName,
    string MachineName,
    string OperatingSystem,
    string AgentVersion,
    string LauncherVersion);

public sealed record DeviceEnrollmentResult(
    Guid DeviceId,
    string DeviceCode,
    string DeviceCredential,
    DateTimeOffset EnrolledAtUtc);

public sealed record DeviceHeartbeatRequest(
    bool HasActiveSession,
    double? CpuUsagePercent,
    long? MemoryUsedBytes,
    long? MemoryTotalBytes,
    long? FreeDiskBytes,
    string AgentVersion,
    string LauncherVersion);

public sealed class CyberDevicePairingService(CyberDbContext database, TimeProvider timeProvider)
{
    public async Task<Guid?> GetAuthenticatedDeviceIdAsync(
        string? credential,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(credential))
            return null;

        var credentialHash = CyberTokenHash.Hash(credential);
        return await database.Devices
            .Where(x => x.CredentialHash == credentialHash && x.IsEnabled)
            .Select(x => (Guid?)x.Id)
            .SingleOrDefaultAsync(cancellationToken);
    }

    private static readonly TimeSpan PairingLifetime = TimeSpan.FromMinutes(5);

    public async Task<string> CreatePairingInvitationAsync(
        Guid managerUserId,
        CancellationToken cancellationToken)
    {
        for (var attempt = 0; attempt < 5; attempt++)
        {
            var code = RandomNumberGenerator.GetInt32(0, 1_000_000).ToString("D6");
            var codeHash = CyberTokenHash.Hash(code);

            // Avoid DateTimeOffset comparisons in SQLite SQL. The code hash has
            // a unique index, and all previously issued codes must never be reused.
            if (await database.PairingInvitations.AnyAsync(
                x => x.CodeHash == codeHash, cancellationToken))
                continue;

            var now = timeProvider.GetUtcNow();
            database.PairingInvitations.Add(new CyberPairingInvitation
            {
                CodeHash = codeHash,
                CreatedByUserId = managerUserId,
                CreatedAtUtc = now,
                ExpiresAtUtc = now.Add(PairingLifetime)
            });

            try
            {
                await database.SaveChangesAsync(cancellationToken);
                return code;
            }
            catch (DbUpdateException) when (attempt < 4)
            {
                database.ChangeTracker.Clear();
            }
        }

        throw new InvalidOperationException("Could not create a unique pairing invitation.");
    }

    public async Task<DeviceEnrollmentResult?> EnrollAsync(
        DeviceEnrollmentRequest request,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(request.PairingCode) ||
            request.PairingCode.Length != 6 ||
            !request.PairingCode.All(char.IsDigit) ||
            !Guid.TryParse(request.DeviceCode, out var installId) ||
            !ValidText(request.DisplayName, 120) ||
            !ValidText(request.MachineName, 120) ||
            !ValidText(request.OperatingSystem, 120) ||
            !ValidText(request.AgentVersion, 40) ||
            !ValidText(request.LauncherVersion, 40))
            return null;

        await using var transaction = await database.Database.BeginTransactionAsync(cancellationToken);
        var now = timeProvider.GetUtcNow();
        var codeHash = CyberTokenHash.Hash(request.PairingCode);
        var invitation = await database.PairingInvitations.SingleOrDefaultAsync(
            x => x.CodeHash == codeHash, cancellationToken);

        // Expiry is checked in managed code, not in a SQLite DateTimeOffset predicate.
        if (invitation is null || invitation.RedeemedAtUtc is not null || invitation.ExpiresAtUtc <= now)
            return null;

        var canonicalCode = installId.ToString("D");
        if (await database.Devices.AnyAsync(x => x.DeviceCode == canonicalCode, cancellationToken))
            return null;

        var credential = CyberTokenHash.CreateToken();
        var device = new CyberDevice
        {
            DeviceCode = canonicalCode,
            DisplayName = request.DisplayName.Trim(),
            MachineName = request.MachineName.Trim(),
            OperatingSystem = request.OperatingSystem.Trim(),
            AgentVersion = request.AgentVersion.Trim(),
            LauncherVersion = request.LauncherVersion.Trim(),
            CredentialHash = CyberTokenHash.Hash(credential),
            Status = CyberDeviceStatus.Online,
            IsEnabled = true,
            RegisteredAtUtc = now,
            LastSeenAtUtc = now
        };

        invitation.RedeemedAtUtc = now;
        database.Devices.Add(device);
        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);

        return new DeviceEnrollmentResult(device.Id, device.DeviceCode, credential, now);
    }

    public async Task<bool> RecordHeartbeatAsync(
        string? credential,
        DeviceHeartbeatRequest request,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(credential) ||
            request.CpuUsagePercent is < 0 or > 100 ||
            request.MemoryUsedBytes is < 0 ||
            request.MemoryTotalBytes is < 0 ||
            request.FreeDiskBytes is < 0 ||
            (request.MemoryUsedBytes.HasValue && request.MemoryTotalBytes.HasValue &&
             request.MemoryUsedBytes.Value > request.MemoryTotalBytes.Value))
            return false;

        var credentialHash = CyberTokenHash.Hash(credential);
        var device = await database.Devices.SingleOrDefaultAsync(
            x => x.CredentialHash == credentialHash && x.IsEnabled,
            cancellationToken);

        if (device is null)
            return false;

        var hasActiveSession = await database.Sessions.AnyAsync(
            x => x.DeviceId == device.Id &&
                 (x.Status == CyberSessionStatus.Running || x.Status == CyberSessionStatus.Paused),
            cancellationToken);

        device.LastSeenAtUtc = timeProvider.GetUtcNow();
        device.Status = device.Status == CyberDeviceStatus.Maintenance
            ? CyberDeviceStatus.Maintenance
            : hasActiveSession ? CyberDeviceStatus.Busy : CyberDeviceStatus.Online;
        device.CpuUsagePercent = request.CpuUsagePercent;
        device.MemoryUsedBytes = request.MemoryUsedBytes;
        device.MemoryTotalBytes = request.MemoryTotalBytes;
        device.FreeDiskBytes = request.FreeDiskBytes;

        if (ValidText(request.AgentVersion, 40))
            device.AgentVersion = request.AgentVersion.Trim();
        if (ValidText(request.LauncherVersion, 40))
            device.LauncherVersion = request.LauncherVersion.Trim();

        await database.SaveChangesAsync(cancellationToken);
        return true;
    }

    private static bool ValidText(string? value, int maxLength) =>
        !string.IsNullOrWhiteSpace(value) &&
        value.Trim().Length <= maxLength &&
        !value.Any(char.IsControl);
}