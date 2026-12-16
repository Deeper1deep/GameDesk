using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612160003_SessionEngine")]
public sealed class SessionEngine : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<string>(
            name: "CustomerName", table: "CyberSessions", type: "TEXT", maxLength: 120, nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "RunningSinceWallMilliseconds", table: "CyberSessions", type: "INTEGER", nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "RunningSinceMonotonicMilliseconds", table: "CyberSessions", type: "INTEGER", nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "RunningSinceBootId", table: "CyberSessions", type: "INTEGER", nullable: true);

        migrationBuilder.CreateTable(
            name: "CyberPricingSettings",
            columns: table => new
            {
                Id = table.Column<int>(type: "INTEGER", nullable: false),
                HourlyRateMinor = table.Column<long>(type: "INTEGER", nullable: false),
                MinimumChargeMinor = table.Column<long>(type: "INTEGER", nullable: false),
                RoundingBucketMilliseconds = table.Column<long>(type: "INTEGER", nullable: false),
                RoundingMode = table.Column<string>(type: "TEXT", maxLength: 16, nullable: false),
                UpdatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberPricingSettings", x => x.Id);
                table.CheckConstraint("CK_CyberPricingSettings_Singleton", "Id = 1");
                table.CheckConstraint("CK_CyberPricingSettings_AmountsNonNegative", "HourlyRateMinor >= 0 AND MinimumChargeMinor >= 0");
                table.CheckConstraint("CK_CyberPricingSettings_RoundingBucketPositive", "RoundingBucketMilliseconds > 0");
            });

        // This repository keeps hand-authored migrations without generated model snapshots.
        // Use provider SQL for the singleton seed so migration SQL generation does not
        // depend on an absent target-model entity mapping.
        migrationBuilder.Sql("""
            INSERT INTO "CyberPricingSettings"
                ("Id", "HourlyRateMinor", "MinimumChargeMinor", "RoundingBucketMilliseconds", "RoundingMode", "UpdatedAtUtc")
            VALUES
                (1, 0, 0, 60000, 'Nearest', '1970-01-01 00:00:00+00:00');
            """);

        migrationBuilder.CreateTable(
            name: "CyberSessionEvents",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                SessionId = table.Column<Guid>(type: "TEXT", nullable: false),
                EventType = table.Column<string>(type: "TEXT", maxLength: 24, nullable: false),
                IdempotencyKey = table.Column<string>(type: "TEXT", maxLength: 128, nullable: false),
                ActorUserId = table.Column<Guid>(type: "TEXT", nullable: true),
                OccurredAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                AccumulatedActiveMilliseconds = table.Column<long>(type: "INTEGER", nullable: false),
                ChargeMinor = table.Column<long>(type: "INTEGER", nullable: true)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberSessionEvents", x => x.Id);
                table.ForeignKey(
                    name: "FK_CyberSessionEvents_CyberSessions_SessionId",
                    column: x => x.SessionId,
                    principalTable: "CyberSessions",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Cascade);
                table.CheckConstraint("CK_CyberSessionEvents_AccumulatedNonNegative", "AccumulatedActiveMilliseconds >= 0");
                table.CheckConstraint("CK_CyberSessionEvents_ChargeNonNegative", "ChargeMinor IS NULL OR ChargeMinor >= 0");
            });

        migrationBuilder.CreateIndex(
            name: "IX_CyberSessions_ActiveDevice",
            table: "CyberSessions",
            column: "DeviceId",
            unique: true,
            filter: "Status IN ('Running','Paused')");

        migrationBuilder.CreateIndex(
            name: "IX_CyberSessionEvents_IdempotencyKey",
            table: "CyberSessionEvents",
            column: "IdempotencyKey",
            unique: true);

        migrationBuilder.CreateIndex(
            name: "IX_CyberSessionEvents_SessionId_OccurredAtUtc",
            table: "CyberSessionEvents",
            columns: new[] { "SessionId", "OccurredAtUtc" });
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropIndex("IX_CyberSessions_ActiveDevice", "CyberSessions");
        migrationBuilder.DropTable("CyberSessionEvents");
        migrationBuilder.DropTable("CyberPricingSettings");
        migrationBuilder.DropColumn("CustomerName", "CyberSessions");
        migrationBuilder.DropColumn("RunningSinceWallMilliseconds", "CyberSessions");
        migrationBuilder.DropColumn("RunningSinceMonotonicMilliseconds", "CyberSessions");
        migrationBuilder.DropColumn("RunningSinceBootId", "CyberSessions");
    }
}