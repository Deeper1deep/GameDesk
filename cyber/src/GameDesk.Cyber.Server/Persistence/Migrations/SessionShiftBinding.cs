using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612180001_SessionShiftBinding")]
public sealed class SessionShiftBinding : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<Guid>(
            name: "ShiftId", table: "CyberSessions", type: "TEXT", nullable: true);
        migrationBuilder.CreateIndex(
            name: "IX_CyberSessions_ShiftId", table: "CyberSessions", column: "ShiftId");
        migrationBuilder.AddForeignKey(
            name: "FK_CyberSessions_CyberShifts_ShiftId",
            table: "CyberSessions", column: "ShiftId",
            principalTable: "CyberShifts", principalColumn: "Id",
            onDelete: ReferentialAction.Restrict);
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropForeignKey(
            name: "FK_CyberSessions_CyberShifts_ShiftId", table: "CyberSessions");
        migrationBuilder.DropIndex(
            name: "IX_CyberSessions_ShiftId", table: "CyberSessions");
        migrationBuilder.DropColumn(name: "ShiftId", table: "CyberSessions");
    }
}
