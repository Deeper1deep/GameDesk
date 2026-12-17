using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612170006_SessionTimeExtensionAndPauseLifecycle")]
public sealed class SessionTimeExtensionAndPauseLifecycle : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<long>(
            name: "ExtraPurchasedMilliseconds",
            table: "CyberSessions",
            type: "INTEGER",
            nullable: false,
            defaultValue: 0L);

        migrationBuilder.AddColumn<long>(
            name: "ExtensionBaseActiveMilliseconds",
            table: "CyberSessions",
            type: "INTEGER",
            nullable: true);
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropColumn(name: "ExtraPurchasedMilliseconds", table: "CyberSessions");
        migrationBuilder.DropColumn(name: "ExtensionBaseActiveMilliseconds", table: "CyberSessions");
    }
}
