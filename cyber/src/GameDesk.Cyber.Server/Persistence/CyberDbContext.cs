using GameDesk.Cyber.Server.Domain;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Persistence;

public sealed class CyberDbContext(DbContextOptions<CyberDbContext> options) : DbContext(options)
{
    public DbSet<CyberDevice> Devices => Set<CyberDevice>();
    public DbSet<CyberSession> Sessions => Set<CyberSession>();
    public DbSet<CyberCustomer> Customers => Set<CyberCustomer>();
    public DbSet<CyberCommandReceipt> CommandReceipts => Set<CyberCommandReceipt>();
    public DbSet<CyberDeviceCommand> DeviceCommands => Set<CyberDeviceCommand>();
    public DbSet<CyberGame> Games => Set<CyberGame>();
    public DbSet<CyberGameInstallation> GameInstallations => Set<CyberGameInstallation>();
    public DbSet<CyberGameRelease> GameReleases => Set<CyberGameRelease>();
    public DbSet<CyberGameDeployment> GameDeployments => Set<CyberGameDeployment>();
    public DbSet<CyberUser> Users => Set<CyberUser>();
    public DbSet<CyberManagerToken> ManagerTokens => Set<CyberManagerToken>();
    public DbSet<CyberPairingInvitation> PairingInvitations => Set<CyberPairingInvitation>();
    public DbSet<CyberPricingSettings> PricingSettings => Set<CyberPricingSettings>();
    public DbSet<CyberSessionEvent> SessionEvents => Set<CyberSessionEvent>();
    public DbSet<CyberShift> Shifts => Set<CyberShift>();
    public DbSet<CyberPayment> Payments => Set<CyberPayment>();
    public DbSet<CyberExpense> Expenses => Set<CyberExpense>();
    public DbSet<CyberAuditEntry> AuditEntries => Set<CyberAuditEntry>();

    protected override void OnModelCreating(ModelBuilder modelBuilder)
    {
        modelBuilder.Entity<CyberDevice>(entity =>
        {
            entity.ToTable("CyberDevices");
            entity.HasKey(x => x.Id);
            entity.Property(x => x.DeviceCode).HasMaxLength(64).IsRequired();
            entity.Property(x => x.DisplayName).HasMaxLength(120).IsRequired();
            entity.Property(x => x.MachineName).HasMaxLength(120).IsRequired();
            entity.Property(x => x.OperatingSystem).HasMaxLength(120).IsRequired();
            entity.Property(x => x.AgentVersion).HasMaxLength(40).IsRequired();
            entity.Property(x => x.LauncherVersion).HasMaxLength(40).IsRequired();
            entity.Property(x => x.CredentialHash).HasMaxLength(64);
            entity.Property(x => x.PublicKeySpki).HasMaxLength(2048);
            entity.Property(x => x.CertificateThumbprint).HasMaxLength(128);
            entity.Property(x => x.Status).HasConversion<string>().HasMaxLength(32);
            entity.HasIndex(x => x.DeviceCode).IsUnique();
            entity.HasIndex(x => x.CredentialHash).IsUnique();
            entity.HasIndex(x => x.MachineName);
            entity.HasIndex(x => x.Status);
            entity.HasIndex(x => x.LastSeenAtUtc);
            entity.Property(x => x.SessionCleanupPending).HasDefaultValue(true);
            entity.Property(x => x.SessionCleanupLastError).HasMaxLength(1000);
            entity.Property(x => x.SessionCleanupOverrideReason).HasMaxLength(500);
            entity.HasIndex(x => x.SessionCleanupPending);
            entity.HasIndex(x => new { x.SessionCleanupPending, x.SessionCleanupPendingSinceUtc });
        });

        modelBuilder.Entity<CyberCustomer>(entity =>
        {
            entity.ToTable("CyberCustomers");
            entity.HasKey(x => x.Id);
            entity.Property(x => x.Name).HasMaxLength(120).IsRequired();
            entity.Property(x => x.NormalizedName).HasMaxLength(120).IsRequired();
            entity.Property(x => x.PhoneNumber).HasMaxLength(40);
            entity.Property(x => x.NormalizedPhoneNumber).HasMaxLength(40).IsRequired();
            entity.HasIndex(x => new { x.NormalizedName, x.NormalizedPhoneNumber }).IsUnique();
            entity.HasIndex(x => x.LastSeenAtUtc);
        });

        modelBuilder.Entity<CyberSession>(entity =>
        {
            entity.ToTable("CyberSessions", table =>
            {
                table.HasCheckConstraint("CK_CyberSessions_AccumulatedNonNegative", "AccumulatedActiveMilliseconds >= 0");
                table.HasCheckConstraint("CK_CyberSessions_RatesNonNegative", "HourlyRateMinor >= 0 AND MinimumChargeMinor >= 0");
                table.HasCheckConstraint("CK_CyberSessions_RoundingBucketPositive", "RoundingBucketMilliseconds > 0");
                table.HasCheckConstraint("CK_CyberSessions_ExtraTimeNonNegative", "ExtraPurchasedMilliseconds >= 0 AND (ExtensionBaseActiveMilliseconds IS NULL OR ExtensionBaseActiveMilliseconds >= 0)");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.CustomerName).HasMaxLength(120);
            entity.HasOne(x => x.Customer).WithMany(x => x.Sessions)
                .HasForeignKey(x => x.CustomerId).OnDelete(DeleteBehavior.SetNull);
            entity.HasIndex(x => x.CustomerId);
            entity.Property(x => x.Status).HasConversion<string>().HasMaxLength(24);
            entity.Property(x => x.RoundingMode).HasMaxLength(16).IsRequired();
            entity.Property(x => x.IdempotencyKey).HasMaxLength(128);
            entity.HasOne(x => x.Device).WithMany(x => x.Sessions)
                .HasForeignKey(x => x.DeviceId).OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => x.ShiftId);
            entity.HasIndex(x => new { x.DeviceId, x.Status });
            entity.HasIndex(x => new { x.DeviceId, x.IdempotencyKey }).IsUnique();
            entity.HasIndex(x => x.DeviceId)
                .IsUnique()
                .HasFilter("Status IN ('Running','Paused')");
        });

        modelBuilder.Entity<CyberCommandReceipt>(entity =>
        {
            entity.ToTable("CyberCommandReceipts");
            entity.HasKey(x => x.CommandId);
            entity.Property(x => x.CommandType).HasMaxLength(64).IsRequired();
            entity.Property(x => x.PayloadSha256).HasMaxLength(64).IsRequired();
            entity.Property(x => x.Status).HasMaxLength(24).IsRequired();
            entity.Property(x => x.ResultCode).HasMaxLength(64);
            entity.HasOne(x => x.Device).WithMany().HasForeignKey(x => x.DeviceId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => new { x.DeviceId, x.ReceivedAtUtc });
        });

        modelBuilder.Entity<CyberDeviceCommand>(entity =>
        {
            entity.ToTable("CyberDeviceCommands", table =>
            {
                table.HasCheckConstraint("CK_CyberDeviceCommands_AttemptCountNonNegative", "AttemptCount >= 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.CommandType).HasMaxLength(64).IsRequired();
            entity.Property(x => x.PayloadJson).HasMaxLength(2048).IsRequired();
            entity.Property(x => x.Status).HasConversion<string>().HasMaxLength(24).IsRequired();
            entity.Property(x => x.ResultCode).HasMaxLength(64);
            entity.Property(x => x.ResultMessage).HasMaxLength(256);
            entity.HasOne(x => x.Device).WithMany(x => x.Commands).HasForeignKey(x => x.DeviceId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasOne(x => x.CreatedByUser).WithMany(x => x.CreatedDeviceCommands)
                .HasForeignKey(x => x.CreatedByUserId).OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => x.IdempotencyKey).IsUnique();
            entity.HasIndex(x => new { x.DeviceId, x.Status, x.CreatedAtUtc });
            entity.HasIndex(x => new { x.Status, x.LeaseExpiresAtUtc });
            entity.HasIndex(x => x.ExpiresAtUtc);
        });

        modelBuilder.Entity<CyberGame>(entity =>
        {
            entity.ToTable("CyberGames", table =>
            {
                table.HasCheckConstraint("CK_CyberGames_SortOrderNonNegative", "SortOrder >= 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.Name).HasMaxLength(100).IsRequired();
            entity.Property(x => x.Description).HasMaxLength(500).IsRequired();
            entity.Property(x => x.Category).HasMaxLength(40).IsRequired();
            entity.HasIndex(x => x.Name).IsUnique();
            entity.HasIndex(x => new { x.IsEnabled, x.SortOrder });
        });

        modelBuilder.Entity<CyberGameInstallation>(entity =>
        {
            entity.ToTable("CyberGameInstallations", table =>
            {
                table.HasCheckConstraint(
                    "CK_CyberGameInstallations_CustomerDataReview",
                    "CustomerDataIsolationVerified = 0 OR (length(trim(CustomerDataReviewNotes)) >= 30 AND CustomerDataReviewedAtUtc IS NOT NULL)");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.ExecutablePath).HasMaxLength(1024).IsRequired();
            entity.Property(x => x.WorkingDirectory).HasMaxLength(1024).IsRequired();
            entity.Property(x => x.Arguments).HasMaxLength(1024).IsRequired();
            entity.Property(x => x.CustomerDataReviewNotes).HasMaxLength(500).IsRequired().HasDefaultValue("");
            entity.Property(x => x.CustomerDataIsolationVerified).HasDefaultValue(false);
            entity.HasOne(x => x.Game).WithMany(x => x.Installations)
                .HasForeignKey(x => x.GameId).OnDelete(DeleteBehavior.Cascade);
            entity.HasOne(x => x.Device).WithMany().HasForeignKey(x => x.DeviceId)
                .OnDelete(DeleteBehavior.Cascade);
            entity.HasIndex(x => new { x.DeviceId, x.GameId }).IsUnique();
            entity.HasIndex(x => new { x.DeviceId, x.IsEnabled });
        });


        modelBuilder.Entity<CyberGameRelease>(entity =>
        {
            entity.ToTable("CyberGameReleases", table =>
            {
                table.HasCheckConstraint("CK_CyberGameReleases_PackageSizePositive", "PackageSizeBytes > 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.Version).HasMaxLength(64).IsRequired();
            entity.Property(x => x.Channel).HasMaxLength(16).IsRequired();
            entity.Property(x => x.PackageFileName).HasMaxLength(80).IsRequired();
            entity.Property(x => x.PackageSha256).HasMaxLength(64).IsRequired();
            entity.Property(x => x.ManifestJson).IsRequired();
            entity.HasOne(x => x.Game).WithMany(x => x.Releases)
                .HasForeignKey(x => x.GameId).OnDelete(DeleteBehavior.Cascade);
            entity.HasIndex(x => new { x.GameId, x.Version, x.Channel }).IsUnique();
            entity.HasIndex(x => new { x.GameId, x.CreatedAtUtc });
        });

        modelBuilder.Entity<CyberGameDeployment>(entity =>
        {
            entity.ToTable("CyberGameDeployments", table =>
            {
                table.HasCheckConstraint("CK_CyberGameDeployments_AttemptCountNonNegative", "AttemptCount >= 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.Status).HasConversion<string>().HasMaxLength(24).IsRequired();
            entity.Property(x => x.ResultMessage).HasMaxLength(240);
            entity.HasOne(x => x.Release).WithMany(x => x.Deployments)
                .HasForeignKey(x => x.ReleaseId).OnDelete(DeleteBehavior.Cascade);
            entity.HasOne(x => x.Device).WithMany().HasForeignKey(x => x.DeviceId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => new { x.ReleaseId, x.DeviceId }).IsUnique();
            entity.HasIndex(x => new { x.DeviceId, x.Status, x.CreatedAtUtc });
            entity.HasIndex(x => new { x.Status, x.LeaseExpiresAtUtc });
        });

        modelBuilder.Entity<CyberUser>(entity =>
        {
            entity.ToTable("CyberUsers");
            entity.HasKey(x => x.Id);
            entity.Property(x => x.UserName).HasMaxLength(40).IsRequired();
            entity.Property(x => x.NormalizedUserName).HasMaxLength(40).IsRequired();
            entity.Property(x => x.DisplayName).HasMaxLength(120).IsRequired();
            entity.Property(x => x.PasswordVerifier).HasMaxLength(512).IsRequired();
            entity.Property(x => x.Role).HasConversion<string>().HasMaxLength(24);
            entity.HasIndex(x => x.NormalizedUserName).IsUnique();
            entity.HasIndex(x => x.IsEnabled);
        });

        modelBuilder.Entity<CyberManagerToken>(entity =>
        {
            entity.ToTable("CyberManagerTokens");
            entity.HasKey(x => x.Id);
            entity.Property(x => x.TokenHash).HasMaxLength(64).IsRequired();
            entity.HasIndex(x => x.TokenHash).IsUnique();
            entity.HasIndex(x => new { x.UserId, x.ExpiresAtUtc });
            entity.HasOne(x => x.User).WithMany(x => x.Tokens).HasForeignKey(x => x.UserId)
                .OnDelete(DeleteBehavior.Cascade);
        });

        modelBuilder.Entity<CyberPairingInvitation>(entity =>
        {
            entity.ToTable("CyberPairingInvitations");
            entity.HasKey(x => x.Id);
            entity.Property(x => x.CodeHash).HasMaxLength(64).IsRequired();
            entity.HasIndex(x => x.CodeHash).IsUnique();
            entity.HasIndex(x => new { x.ExpiresAtUtc, x.RedeemedAtUtc });
            entity.HasOne(x => x.CreatedByUser).WithMany().HasForeignKey(x => x.CreatedByUserId)
                .OnDelete(DeleteBehavior.Restrict);
        });

        modelBuilder.Entity<CyberShift>(entity =>
        {
            entity.ToTable("CyberShifts", table =>
            {
                table.HasCheckConstraint("CK_CyberShifts_OpeningFloatNonNegative", "OpeningFloatMinor >= 0");
                table.HasCheckConstraint("CK_CyberShifts_CountsNonNegative",
                    "CountedCashMinor IS NULL OR CountedCashMinor >= 0");
                table.HasCheckConstraint("CK_CyberShifts_OpenShiftKey", "OpenShiftKey IS NULL OR OpenShiftKey = 1");
            });
            entity.HasKey(x => x.Id);
            entity.HasOne<CyberUser>().WithMany().HasForeignKey(x => x.OpenedByUserId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasOne<CyberUser>().WithMany().HasForeignKey(x => x.ClosedByUserId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => x.OpenShiftKey).IsUnique();
            entity.HasIndex(x => x.ClosedAtUtc);
            entity.HasIndex(x => x.OpenedAtUtc);
        });

        modelBuilder.Entity<CyberPayment>(entity =>
        {
            entity.ToTable("CyberPayments", table =>
            {
                table.HasCheckConstraint("CK_CyberPayments_AmountsNonNegative",
                    "AmountMinor >= 0 AND ReceivedMinor >= 0 AND ChangeMinor >= 0");
                table.HasCheckConstraint("CK_CyberPayments_ReceivedCoversAmount",
                    "ReceivedMinor >= AmountMinor");
                table.HasCheckConstraint("CK_CyberPayments_ActiveNonNegative", "ActiveMilliseconds >= 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.InvoiceNumber).HasMaxLength(40).IsRequired();
            entity.Property(x => x.PaymentMethod).HasMaxLength(16).IsRequired();
            entity.Property(x => x.DeviceNameSnapshot).HasMaxLength(120).IsRequired();
            entity.Property(x => x.CashierDisplayNameSnapshot).HasMaxLength(120).IsRequired();
            entity.Property(x => x.RefundReason).HasMaxLength(500);
            entity.Property(x => x.CancellationReason).HasMaxLength(500);
            entity.HasOne<CyberSession>().WithMany().HasForeignKey(x => x.SessionId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasOne<CyberShift>().WithMany().HasForeignKey(x => x.ShiftId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasOne<CyberUser>().WithMany().HasForeignKey(x => x.CashierUserId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => x.SessionId).IsUnique();
            entity.HasIndex(x => x.InvoiceNumber).IsUnique();
            entity.HasIndex(x => x.IdempotencyKey).IsUnique();
            entity.HasIndex(x => new { x.ShiftId, x.PaidAtUtcUnixMilliseconds });
            entity.HasIndex(x => new { x.PaymentMethod, x.PaidAtUtcUnixMilliseconds });
            entity.HasIndex(x => x.RefundedAtUtcUnixMilliseconds);
            entity.HasIndex(x => x.RefundShiftId);
            entity.HasIndex(x => x.CancelledAtUtcUnixMilliseconds);
        });

        modelBuilder.Entity<CyberExpense>(entity =>
        {
            entity.ToTable("CyberExpenses", table =>
            {
                table.HasCheckConstraint("CK_CyberExpenses_AmountPositive", "AmountMinor > 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.Description).HasMaxLength(240).IsRequired();
            entity.Property(x => x.PaymentMethod).HasMaxLength(16).IsRequired();
            entity.HasOne<CyberShift>().WithMany().HasForeignKey(x => x.ShiftId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasOne<CyberUser>().WithMany().HasForeignKey(x => x.RecordedByUserId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => new { x.ShiftId, x.CreatedAtUtcUnixMilliseconds });
        });

        modelBuilder.Entity<CyberAuditEntry>(entity =>
        {
            entity.ToTable("CyberAuditEntries");
            entity.HasKey(x => x.Id);
            entity.Property(x => x.ActorDisplayNameSnapshot).HasMaxLength(120).IsRequired();
            entity.Property(x => x.Action).HasMaxLength(80).IsRequired();
            entity.Property(x => x.TargetType).HasMaxLength(80).IsRequired();
            entity.Property(x => x.TargetId).HasMaxLength(80).IsRequired();
            entity.Property(x => x.DetailsJson).HasMaxLength(2048).IsRequired();
            entity.HasOne<CyberUser>().WithMany().HasForeignKey(x => x.ActorUserId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => x.OccurredAtUtcUnixMilliseconds);
            entity.HasIndex(x => new { x.ActorUserId, x.OccurredAtUtcUnixMilliseconds });
        });

        modelBuilder.Entity<CyberPricingSettings>(entity =>
        {
            entity.ToTable("CyberPricingSettings", table =>
            {
                table.HasCheckConstraint("CK_CyberPricingSettings_Singleton", "Id = 1");
                table.HasCheckConstraint("CK_CyberPricingSettings_AmountsNonNegative", "HourlyRateMinor >= 0 AND MinimumChargeMinor >= 0");
                table.HasCheckConstraint("CK_CyberPricingSettings_RoundingBucketPositive", "RoundingBucketMilliseconds > 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.RoundingMode).HasMaxLength(16).IsRequired();
        });

        modelBuilder.Entity<CyberSessionEvent>(entity =>
        {
            entity.ToTable("CyberSessionEvents", table =>
            {
                table.HasCheckConstraint("CK_CyberSessionEvents_AccumulatedNonNegative", "AccumulatedActiveMilliseconds >= 0");
                table.HasCheckConstraint("CK_CyberSessionEvents_ChargeNonNegative", "ChargeMinor IS NULL OR ChargeMinor >= 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.EventType).HasMaxLength(24).IsRequired();
            entity.Property(x => x.IdempotencyKey).HasMaxLength(128).IsRequired();
            entity.HasIndex(x => x.IdempotencyKey).IsUnique();
            entity.HasIndex(x => new { x.SessionId, x.OccurredAtUtc });
            entity.HasOne(x => x.Session).WithMany(x => x.Events)
                .HasForeignKey(x => x.SessionId).OnDelete(DeleteBehavior.Cascade);
        });
    }
}