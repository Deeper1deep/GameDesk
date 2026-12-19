using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612160004_DeviceCommands")]
public sealed class DeviceCommands : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.CreateTable(
            name: "CyberDeviceCommands",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                DeviceId = table.Column<Guid>(type: "TEXT", nullable: false),
                CreatedByUserId = table.Column<Guid>(type: "TEXT", nullable: false),
                CommandType = table.Column<string>(type: "TEXT", maxLength: 64, nullable: false),
                PayloadJson = table.Column<string>(type: "TEXT", maxLength: 2048, nullable: false),
                IdempotencyKey = table.Column<Guid>(type: "TEXT", nullable: false),
                Status = table.Column<string>(type: "TEXT", maxLength: 24, nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                ExpiresAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                ClaimedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                LeaseExpiresAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                CompletedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                AttemptCount = table.Column<int>(type: "INTEGER", nullable: false),
                ResultCode = table.Column<string>(type: "TEXT", maxLength: 64, nullable: true),
                ResultMessage = table.Column<string>(type: "TEXT", maxLength: 256, nullable: true)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberDeviceCommands", x => x.Id);
                table.ForeignKey(
                    name: "FK_CyberDeviceCommands_CyberDevices_DeviceId",
                    column: x => x.DeviceId,
                    principalTable: "CyberDevices",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Restrict);
                table.ForeignKey(
                    name: "FK_CyberDeviceCommands_CyberUsers_CreatedByUserId",
                    column: x => x.CreatedByUserId,
                    principalTable: "CyberUsers",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Restrict);
                table.CheckConstraint(
                    "CK_CyberDeviceCommands_AttemptCountNonNegative",
                    "AttemptCount >= 0");
            });

        migrationBuilder.CreateIndex(
            name: "IX_CyberDeviceCommands_IdempotencyKey",
            table: "CyberDeviceCommands",
            column: "IdempotencyKey",
            unique: true);
        migrationBuilder.CreateIndex(
            name: "IX_CyberDeviceCommands_DeviceId_Status_CreatedAtUtc",
            table: "CyberDeviceCommands",
            columns: new[] { "DeviceId", "Status", "CreatedAtUtc" });
        migrationBuilder.CreateIndex(
            name: "IX_CyberDeviceCommands_Status_LeaseExpiresAtUtc",
            table: "CyberDeviceCommands",
            columns: new[] { "Status", "LeaseExpiresAtUtc" });
        migrationBuilder.CreateIndex(
            name: "IX_CyberDeviceCommands_ExpiresAtUtc",
            table: "CyberDeviceCommands",
            column: "ExpiresAtUtc");
        migrationBuilder.CreateIndex(
            name: "IX_CyberDeviceCommands_CreatedByUserId",
            table: "CyberDeviceCommands",
            column: "CreatedByUserId");
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropTable("CyberDeviceCommands");
    }
}