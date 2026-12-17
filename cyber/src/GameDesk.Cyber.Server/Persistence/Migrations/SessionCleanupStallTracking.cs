using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612170007_SessionCleanupStallTracking")]
public sealed class SessionCleanupStallTracking : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<DateTimeOffset>("SessionCleanupPendingSinceUtc", "CyberDevices", type: "TEXT", nullable: true);
        migrationBuilder.AddColumn<DateTimeOffset>("SessionCleanupStalledAtUtc", "CyberDevices", type: "TEXT", nullable: true);
        migrationBuilder.AddColumn<string>("SessionCleanupLastError", "CyberDevices", type: "TEXT", maxLength: 1000, nullable: true);
        migrationBuilder.AddColumn<DateTimeOffset>("SessionCleanupOverrideAtUtc", "CyberDevices", type: "TEXT", nullable: true);
        migrationBuilder.AddColumn<string>("SessionCleanupOverrideReason", "CyberDevices", type: "TEXT", maxLength: 500, nullable: true);
        migrationBuilder.Sql(
            "UPDATE CyberDevices SET SessionCleanupPendingSinceUtc = RegisteredAtUtc " +
            "WHERE SessionCleanupPending = 1 AND SessionCleanupPendingSinceUtc IS NULL;");
        migrationBuilder.CreateIndex(
            name: "IX_CyberDevices_SessionCleanupPending_SessionCleanupPendingSinceUtc",
            table: "CyberDevices",
            columns: new[] { "SessionCleanupPending", "SessionCleanupPendingSinceUtc" });
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropIndex("IX_CyberDevices_SessionCleanupPending_SessionCleanupPendingSinceUtc", "CyberDevices");
        migrationBuilder.DropColumn("SessionCleanupPendingSinceUtc", "CyberDevices");
        migrationBuilder.DropColumn("SessionCleanupStalledAtUtc", "CyberDevices");
        migrationBuilder.DropColumn("SessionCleanupLastError", "CyberDevices");
        migrationBuilder.DropColumn("SessionCleanupOverrideAtUtc", "CyberDevices");
        migrationBuilder.DropColumn("SessionCleanupOverrideReason", "CyberDevices");
    }
}
