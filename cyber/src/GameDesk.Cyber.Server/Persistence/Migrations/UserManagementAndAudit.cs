using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612170005_UserManagementAndAudit")]
public sealed class UserManagementAndAudit : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.CreateTable(
            name: "CyberAuditEntries",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                ActorUserId = table.Column<Guid>(type: "TEXT", nullable: false),
                ActorDisplayNameSnapshot = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                Action = table.Column<string>(type: "TEXT", maxLength: 80, nullable: false),
                TargetType = table.Column<string>(type: "TEXT", maxLength: 80, nullable: false),
                TargetId = table.Column<string>(type: "TEXT", maxLength: 80, nullable: false),
                DetailsJson = table.Column<string>(type: "TEXT", maxLength: 2048, nullable: false),
                OccurredAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                OccurredAtUtcUnixMilliseconds = table.Column<long>(type: "INTEGER", nullable: false)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberAuditEntries", x => x.Id);
                table.ForeignKey("FK_CyberAuditEntries_CyberUsers_ActorUserId", x => x.ActorUserId,
                    "CyberUsers", "Id", onDelete: ReferentialAction.Restrict);
            });

        migrationBuilder.CreateIndex(
            name: "IX_CyberAuditEntries_OccurredAtUtcUnixMilliseconds",
            table: "CyberAuditEntries",
            column: "OccurredAtUtcUnixMilliseconds");
        migrationBuilder.CreateIndex(
            name: "IX_CyberAuditEntries_ActorUserId_OccurredAtUtcUnixMilliseconds",
            table: "CyberAuditEntries",
            columns: new[] { "ActorUserId", "OccurredAtUtcUnixMilliseconds" });
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropTable("CyberAuditEntries");
    }
}
