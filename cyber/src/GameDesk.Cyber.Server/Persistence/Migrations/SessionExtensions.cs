using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612170003_SessionExtensions")]
public sealed class SessionExtensions : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<long>(
            name: "AddedDurationMilliseconds",
            table: "CyberSessionEvents",
            type: "INTEGER",
            nullable: true);
        migrationBuilder.AddCheckConstraint(
            name: "CK_CyberSessionEvents_AddedDurationPositive",
            table: "CyberSessionEvents",
            sql: "AddedDurationMilliseconds IS NULL OR AddedDurationMilliseconds > 0");
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropCheckConstraint(
            name: "CK_CyberSessionEvents_AddedDurationPositive",
            table: "CyberSessionEvents");
        migrationBuilder.DropColumn(
            name: "AddedDurationMilliseconds",
            table: "CyberSessionEvents");
    }
}
