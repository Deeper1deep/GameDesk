using GameDesk.Cyber.Server.Domain;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Persistence;

public sealed class CyberDbContext(DbContextOptions<CyberDbContext> options) : DbContext(options)
{
    public DbSet<CyberDevice> Devices => Set<CyberDevice>();
    public DbSet<CyberSession> Sessions => Set<CyberSession>();
    public DbSet<CyberCommandReceipt> CommandReceipts => Set<CyberCommandReceipt>();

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
            entity.Property(x => x.PublicKeySpki).HasMaxLength(2048);
            entity.Property(x => x.CertificateThumbprint).HasMaxLength(128);
            entity.Property(x => x.Status).HasConversion<string>().HasMaxLength(32);
            entity.HasIndex(x => x.DeviceCode).IsUnique();
            entity.HasIndex(x => x.MachineName);
            entity.HasIndex(x => x.Status);
            entity.HasIndex(x => x.LastSeenAtUtc);
        });

        modelBuilder.Entity<CyberSession>(entity =>
        {
            entity.ToTable("CyberSessions", table =>
            {
                table.HasCheckConstraint("CK_CyberSessions_AccumulatedNonNegative", "AccumulatedActiveMilliseconds >= 0");
                table.HasCheckConstraint("CK_CyberSessions_RatesNonNegative", "HourlyRateMinor >= 0 AND MinimumChargeMinor >= 0");
                table.HasCheckConstraint("CK_CyberSessions_RoundingBucketPositive", "RoundingBucketMilliseconds > 0");
            });
            entity.HasKey(x => x.Id);
            entity.Property(x => x.Status).HasConversion<string>().HasMaxLength(24);
            entity.Property(x => x.RoundingMode).HasMaxLength(16).IsRequired();
            entity.Property(x => x.IdempotencyKey).HasMaxLength(128);
            entity.HasOne(x => x.Device)
                .WithMany(x => x.Sessions)
                .HasForeignKey(x => x.DeviceId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => new { x.DeviceId, x.Status });
            entity.HasIndex(x => new { x.DeviceId, x.IdempotencyKey }).IsUnique();
        });

        modelBuilder.Entity<CyberCommandReceipt>(entity =>
        {
            entity.ToTable("CyberCommandReceipts");
            entity.HasKey(x => x.CommandId);
            entity.Property(x => x.CommandType).HasMaxLength(64).IsRequired();
            entity.Property(x => x.PayloadSha256).HasMaxLength(64).IsRequired();
            entity.Property(x => x.Status).HasMaxLength(24).IsRequired();
            entity.Property(x => x.ResultCode).HasMaxLength(64);
            entity.HasOne(x => x.Device)
                .WithMany()
                .HasForeignKey(x => x.DeviceId)
                .OnDelete(DeleteBehavior.Restrict);
            entity.HasIndex(x => new { x.DeviceId, x.ReceivedAtUtc });
        });
    }
}