using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612190002_InvoiceAdjustments")]
public sealed class InvoiceAdjustments : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<DateTimeOffset>(
            name: "RefundedAtUtc", table: "CyberPayments", type: "TEXT", nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "RefundedAtUtcUnixMilliseconds", table: "CyberPayments", type: "INTEGER",
            nullable: false, defaultValue: 0L);
        migrationBuilder.AddColumn<string>(
            name: "RefundReason", table: "CyberPayments", type: "TEXT", maxLength: 500, nullable: true);
        migrationBuilder.AddColumn<Guid>(
            name: "RefundedByUserId", table: "CyberPayments", type: "TEXT", nullable: true);
        migrationBuilder.AddColumn<Guid>(
            name: "RefundShiftId", table: "CyberPayments", type: "TEXT", nullable: true);
        migrationBuilder.AddColumn<DateTimeOffset>(
            name: "CancelledAtUtc", table: "CyberPayments", type: "TEXT", nullable: true);
        migrationBuilder.AddColumn<long>(
            name: "CancelledAtUtcUnixMilliseconds", table: "CyberPayments", type: "INTEGER",
            nullable: false, defaultValue: 0L);
        migrationBuilder.AddColumn<string>(
            name: "CancellationReason", table: "CyberPayments", type: "TEXT", maxLength: 500, nullable: true);
        migrationBuilder.AddColumn<Guid>(
            name: "CancelledByUserId", table: "CyberPayments", type: "TEXT", nullable: true);

        migrationBuilder.CreateIndex("IX_CyberPayments_RefundShiftId", "CyberPayments", "RefundShiftId");
        migrationBuilder.CreateIndex("IX_CyberPayments_RefundedAtUtcUnixMilliseconds",
            "CyberPayments", "RefundedAtUtcUnixMilliseconds");
        migrationBuilder.CreateIndex("IX_CyberPayments_CancelledAtUtcUnixMilliseconds",
            "CyberPayments", "CancelledAtUtcUnixMilliseconds");
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropIndex("IX_CyberPayments_RefundShiftId", "CyberPayments");
        migrationBuilder.DropIndex("IX_CyberPayments_RefundedAtUtcUnixMilliseconds", "CyberPayments");
        migrationBuilder.DropIndex("IX_CyberPayments_CancelledAtUtcUnixMilliseconds", "CyberPayments");
        migrationBuilder.DropColumn("RefundedAtUtc", "CyberPayments");
        migrationBuilder.DropColumn("RefundedAtUtcUnixMilliseconds", "CyberPayments");
        migrationBuilder.DropColumn("RefundReason", "CyberPayments");
        migrationBuilder.DropColumn("RefundedByUserId", "CyberPayments");
        migrationBuilder.DropColumn("RefundShiftId", "CyberPayments");
        migrationBuilder.DropColumn("CancelledAtUtc", "CyberPayments");
        migrationBuilder.DropColumn("CancelledAtUtcUnixMilliseconds", "CyberPayments");
        migrationBuilder.DropColumn("CancellationReason", "CyberPayments");
        migrationBuilder.DropColumn("CancelledByUserId", "CyberPayments");
    }
}