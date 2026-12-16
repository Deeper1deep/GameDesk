using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612160002_AuthAndPairing")]
public sealed class AuthAndPairing : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.CreateTable(
            name: "CyberUsers",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                UserName = table.Column<string>(type: "TEXT", maxLength: 40, nullable: false),
                NormalizedUserName = table.Column<string>(type: "TEXT", maxLength: 40, nullable: false),
                DisplayName = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                PasswordVerifier = table.Column<string>(type: "TEXT", maxLength: 512, nullable: false),
                Role = table.Column<string>(type: "TEXT", maxLength: 24, nullable: false),
                IsEnabled = table.Column<bool>(type: "INTEGER", nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                LastLoginAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true)
            },
            constraints: table => table.PrimaryKey("PK_CyberUsers", x => x.Id));

        migrationBuilder.CreateTable(
            name: "CyberManagerTokens",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                UserId = table.Column<Guid>(type: "TEXT", nullable: false),
                TokenHash = table.Column<string>(type: "TEXT", maxLength: 64, nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                ExpiresAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                RevokedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberManagerTokens", x => x.Id);
                table.ForeignKey("FK_CyberManagerTokens_CyberUsers_UserId", x => x.UserId,
                    "CyberUsers", "Id", onDelete: ReferentialAction.Cascade);
            });

        migrationBuilder.CreateTable(
            name: "CyberPairingInvitations",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                CodeHash = table.Column<string>(type: "TEXT", maxLength: 64, nullable: false),
                CreatedByUserId = table.Column<Guid>(type: "TEXT", nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                ExpiresAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                RedeemedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberPairingInvitations", x => x.Id);
                table.ForeignKey("FK_CyberPairingInvitations_CyberUsers_CreatedByUserId", x => x.CreatedByUserId,
                    "CyberUsers", "Id", onDelete: ReferentialAction.Restrict);
            });

        migrationBuilder.AddColumn<string>(
            name: "CredentialHash", table: "CyberDevices", type: "TEXT", maxLength: 64, nullable: true);
        migrationBuilder.AddColumn<double>(
            name: "CpuUsagePercent", table: "CyberDevices", type: "REAL", nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "MemoryUsedBytes", table: "CyberDevices", type: "INTEGER", nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "MemoryTotalBytes", table: "CyberDevices", type: "INTEGER", nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "FreeDiskBytes", table: "CyberDevices", type: "INTEGER", nullable: true);

        migrationBuilder.CreateIndex("IX_CyberUsers_NormalizedUserName", "CyberUsers", "NormalizedUserName", unique: true);
        migrationBuilder.CreateIndex("IX_CyberUsers_IsEnabled", "CyberUsers", "IsEnabled");
        migrationBuilder.CreateIndex("IX_CyberManagerTokens_TokenHash", "CyberManagerTokens", "TokenHash", unique: true);
        migrationBuilder.CreateIndex("IX_CyberManagerTokens_UserId_ExpiresAtUtc", "CyberManagerTokens", new[] { "UserId", "ExpiresAtUtc" });
        migrationBuilder.CreateIndex("IX_CyberPairingInvitations_CodeHash", "CyberPairingInvitations", "CodeHash", unique: true);
        migrationBuilder.CreateIndex("IX_CyberPairingInvitations_ExpiresAtUtc_RedeemedAtUtc", "CyberPairingInvitations", new[] { "ExpiresAtUtc", "RedeemedAtUtc" });
        migrationBuilder.CreateIndex("IX_CyberPairingInvitations_CreatedByUserId", "CyberPairingInvitations", "CreatedByUserId");
        migrationBuilder.CreateIndex("IX_CyberDevices_CredentialHash", "CyberDevices", "CredentialHash", unique: true);
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropIndex("IX_CyberDevices_CredentialHash", "CyberDevices");
        migrationBuilder.DropColumn("CredentialHash", "CyberDevices");
        migrationBuilder.DropColumn("CpuUsagePercent", "CyberDevices");
        migrationBuilder.DropColumn("MemoryUsedBytes", "CyberDevices");
        migrationBuilder.DropColumn("MemoryTotalBytes", "CyberDevices");
        migrationBuilder.DropColumn("FreeDiskBytes", "CyberDevices");
        migrationBuilder.DropTable("CyberPairingInvitations");
        migrationBuilder.DropTable("CyberManagerTokens");
        migrationBuilder.DropTable("CyberUsers");
    }
}