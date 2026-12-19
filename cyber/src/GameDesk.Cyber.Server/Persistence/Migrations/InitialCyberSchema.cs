using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612160001_InitialCyberSchema")]
public sealed class InitialCyberSchema : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.CreateTable(
            name: "CyberDevices",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                DeviceCode = table.Column<string>(type: "TEXT", maxLength: 64, nullable: false),
                DisplayName = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                MachineName = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                OperatingSystem = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                AgentVersion = table.Column<string>(type: "TEXT", maxLength: 40, nullable: false),
                LauncherVersion = table.Column<string>(type: "TEXT", maxLength: 40, nullable: false),
                PublicKeySpki = table.Column<string>(type: "TEXT", maxLength: 2048, nullable: true),
                CertificateThumbprint = table.Column<string>(type: "TEXT", maxLength: 128, nullable: true),
                Status = table.Column<string>(type: "TEXT", maxLength: 32, nullable: false),
                IsEnabled = table.Column<bool>(type: "INTEGER", nullable: false),
                RegisteredAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                LastSeenAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true)
            },
            constraints: table => table.PrimaryKey("PK_CyberDevices", x => x.Id));

        migrationBuilder.CreateTable(
            name: "CyberSessions",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                DeviceId = table.Column<Guid>(type: "TEXT", nullable: false),
                Status = table.Column<string>(type: "TEXT", maxLength: 24, nullable: false),
                StartedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                LastResumedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                EndedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                AccumulatedActiveMilliseconds = table.Column<long>(type: "INTEGER", nullable: false),
                HourlyRateMinor = table.Column<long>(type: "INTEGER", nullable: false),
                MinimumChargeMinor = table.Column<long>(type: "INTEGER", nullable: false),
                RoundingBucketMilliseconds = table.Column<long>(type: "INTEGER", nullable: false),
                RoundingMode = table.Column<string>(type: "TEXT", maxLength: 16, nullable: false),
                PlannedDurationMilliseconds = table.Column<long>(type: "INTEGER", nullable: true),
                FinalPlayChargeMinor = table.Column<long>(type: "INTEGER", nullable: true),
                IdempotencyKey = table.Column<string>(type: "TEXT", maxLength: 128, nullable: true)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberSessions", x => x.Id);
                table.ForeignKey(
                    name: "FK_CyberSessions_CyberDevices_DeviceId",
                    column: x => x.DeviceId,
                    principalTable: "CyberDevices",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Restrict);
            });

        migrationBuilder.CreateTable(
            name: "CyberCommandReceipts",
            columns: table => new
            {
                CommandId = table.Column<Guid>(type: "TEXT", nullable: false),
                DeviceId = table.Column<Guid>(type: "TEXT", nullable: false),
                CommandType = table.Column<string>(type: "TEXT", maxLength: 64, nullable: false),
                PayloadSha256 = table.Column<string>(type: "TEXT", maxLength: 64, nullable: false),
                Status = table.Column<string>(type: "TEXT", maxLength: 24, nullable: false),
                ReceivedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                CompletedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                ResultCode = table.Column<string>(type: "TEXT", maxLength: 64, nullable: true)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberCommandReceipts", x => x.CommandId);
                table.ForeignKey(
                    name: "FK_CyberCommandReceipts_CyberDevices_DeviceId",
                    column: x => x.DeviceId,
                    principalTable: "CyberDevices",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Restrict);
            });

        migrationBuilder.CreateIndex("IX_CyberDevices_DeviceCode", "CyberDevices", "DeviceCode", unique: true);
        migrationBuilder.CreateIndex("IX_CyberDevices_MachineName", "CyberDevices", "MachineName");
        migrationBuilder.CreateIndex("IX_CyberDevices_Status", "CyberDevices", "Status");
        migrationBuilder.CreateIndex("IX_CyberDevices_LastSeenAtUtc", "CyberDevices", "LastSeenAtUtc");
        migrationBuilder.CreateIndex("IX_CyberSessions_DeviceId_Status", "CyberSessions", new[] { "DeviceId", "Status" });
        migrationBuilder.CreateIndex("IX_CyberSessions_DeviceId_IdempotencyKey", "CyberSessions", new[] { "DeviceId", "IdempotencyKey" }, unique: true);
        migrationBuilder.CreateIndex("IX_CyberCommandReceipts_DeviceId_ReceivedAtUtc", "CyberCommandReceipts", new[] { "DeviceId", "ReceivedAtUtc" });
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropTable(name: "CyberCommandReceipts");
        migrationBuilder.DropTable(name: "CyberSessions");
        migrationBuilder.DropTable(name: "CyberDevices");
    }
}