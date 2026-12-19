using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612170002_SessionCleanupGuard")]
public sealed class SessionCleanupGuard : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<bool>(
            name: "SessionCleanupPending",
            table: "CyberDevices",
            type: "INTEGER",
            nullable: false,
            defaultValue: true);

        migrationBuilder.CreateIndex(
            name: "IX_CyberDevices_SessionCleanupPending",
            table: "CyberDevices",
            column: "SessionCleanupPending");
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropIndex("IX_CyberDevices_SessionCleanupPending", "CyberDevices");
        migrationBuilder.DropColumn("SessionCleanupPending", "CyberDevices");
    }
}
