using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612170004_CashierAndCheckout")]
public sealed class CashierAndCheckout : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.CreateTable(
            name: "CyberShifts",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                OpenedByUserId = table.Column<Guid>(type: "TEXT", nullable: false),
                OpenedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                OpeningFloatMinor = table.Column<long>(type: "INTEGER", nullable: false),
                OpenShiftKey = table.Column<int>(type: "INTEGER", nullable: true),
                ClosedByUserId = table.Column<Guid>(type: "TEXT", nullable: true),
                ClosedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                CountedCashMinor = table.Column<long>(type: "INTEGER", nullable: true),
                ExpectedCashMinor = table.Column<long>(type: "INTEGER", nullable: true),
                CashDifferenceMinor = table.Column<long>(type: "INTEGER", nullable: true)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberShifts", x => x.Id);
                table.CheckConstraint("CK_CyberShifts_OpeningFloatNonNegative", "OpeningFloatMinor >= 0");
                table.CheckConstraint("CK_CyberShifts_CountsNonNegative",
                    "CountedCashMinor IS NULL OR CountedCashMinor >= 0");
                table.CheckConstraint("CK_CyberShifts_OpenShiftKey", "OpenShiftKey IS NULL OR OpenShiftKey = 1");
                table.ForeignKey("FK_CyberShifts_CyberUsers_OpenedByUserId", x => x.OpenedByUserId,
                    "CyberUsers", "Id", onDelete: ReferentialAction.Restrict);
                table.ForeignKey("FK_CyberShifts_CyberUsers_ClosedByUserId", x => x.ClosedByUserId,
                    "CyberUsers", "Id", onDelete: ReferentialAction.Restrict);
            });

        migrationBuilder.CreateTable(
            name: "CyberPayments",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                SessionId = table.Column<Guid>(type: "TEXT", nullable: false),
                ShiftId = table.Column<Guid>(type: "TEXT", nullable: false),
                CashierUserId = table.Column<Guid>(type: "TEXT", nullable: false),
                IdempotencyKey = table.Column<Guid>(type: "TEXT", nullable: false),
                InvoiceNumber = table.Column<string>(type: "TEXT", maxLength: 40, nullable: false),
                PaymentMethod = table.Column<string>(type: "TEXT", maxLength: 16, nullable: false),
                AmountMinor = table.Column<long>(type: "INTEGER", nullable: false),
                ReceivedMinor = table.Column<long>(type: "INTEGER", nullable: false),
                ChangeMinor = table.Column<long>(type: "INTEGER", nullable: false),
                DeviceNameSnapshot = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                SessionStartedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                SessionEndedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                ActiveMilliseconds = table.Column<long>(type: "INTEGER", nullable: false),
                CashierDisplayNameSnapshot = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                PaidAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                PaidAtUtcUnixMilliseconds = table.Column<long>(type: "INTEGER", nullable: false)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberPayments", x => x.Id);
                table.CheckConstraint("CK_CyberPayments_AmountsNonNegative",
                    "AmountMinor >= 0 AND ReceivedMinor >= 0 AND ChangeMinor >= 0");
                table.CheckConstraint("CK_CyberPayments_ReceivedCoversAmount",
                    "ReceivedMinor >= AmountMinor");
                table.CheckConstraint("CK_CyberPayments_ActiveNonNegative", "ActiveMilliseconds >= 0");
                table.ForeignKey("FK_CyberPayments_CyberSessions_SessionId", x => x.SessionId,
                    "CyberSessions", "Id", onDelete: ReferentialAction.Restrict);
                table.ForeignKey("FK_CyberPayments_CyberShifts_ShiftId", x => x.ShiftId,
                    "CyberShifts", "Id", onDelete: ReferentialAction.Restrict);
                table.ForeignKey("FK_CyberPayments_CyberUsers_CashierUserId", x => x.CashierUserId,
                    "CyberUsers", "Id", onDelete: ReferentialAction.Restrict);
            });

        migrationBuilder.CreateTable(
            name: "CyberExpenses",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                ShiftId = table.Column<Guid>(type: "TEXT", nullable: false),
                RecordedByUserId = table.Column<Guid>(type: "TEXT", nullable: false),
                Description = table.Column<string>(type: "TEXT", maxLength: 240, nullable: false),
                PaymentMethod = table.Column<string>(type: "TEXT", maxLength: 16, nullable: false),
                AmountMinor = table.Column<long>(type: "INTEGER", nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                CreatedAtUtcUnixMilliseconds = table.Column<long>(type: "INTEGER", nullable: false)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberExpenses", x => x.Id);
                table.CheckConstraint("CK_CyberExpenses_AmountPositive", "AmountMinor > 0");
                table.ForeignKey("FK_CyberExpenses_CyberShifts_ShiftId", x => x.ShiftId,
                    "CyberShifts", "Id", onDelete: ReferentialAction.Restrict);
                table.ForeignKey("FK_CyberExpenses_CyberUsers_RecordedByUserId", x => x.RecordedByUserId,
                    "CyberUsers", "Id", onDelete: ReferentialAction.Restrict);
            });

        migrationBuilder.CreateIndex("IX_CyberShifts_OpenedByUserId", "CyberShifts", "OpenedByUserId");
        migrationBuilder.CreateIndex("IX_CyberShifts_ClosedByUserId", "CyberShifts", "ClosedByUserId");
        migrationBuilder.CreateIndex("IX_CyberShifts_OpenShiftKey", "CyberShifts", "OpenShiftKey", unique: true);
        migrationBuilder.CreateIndex("IX_CyberShifts_ClosedAtUtc", "CyberShifts", "ClosedAtUtc");
        migrationBuilder.CreateIndex("IX_CyberShifts_OpenedAtUtc", "CyberShifts", "OpenedAtUtc");

        migrationBuilder.CreateIndex("IX_CyberPayments_SessionId", "CyberPayments", "SessionId", unique: true);
        migrationBuilder.CreateIndex("IX_CyberPayments_InvoiceNumber", "CyberPayments", "InvoiceNumber", unique: true);
        migrationBuilder.CreateIndex("IX_CyberPayments_IdempotencyKey", "CyberPayments", "IdempotencyKey", unique: true);
        migrationBuilder.CreateIndex("IX_CyberPayments_ShiftId_PaidAtUtcUnixMilliseconds", "CyberPayments",
            new[] { "ShiftId", "PaidAtUtcUnixMilliseconds" });
        migrationBuilder.CreateIndex("IX_CyberPayments_PaymentMethod_PaidAtUtcUnixMilliseconds", "CyberPayments",
            new[] { "PaymentMethod", "PaidAtUtcUnixMilliseconds" });

        migrationBuilder.CreateIndex("IX_CyberExpenses_ShiftId_CreatedAtUtcUnixMilliseconds", "CyberExpenses",
            new[] { "ShiftId", "CreatedAtUtcUnixMilliseconds" });
        migrationBuilder.CreateIndex("IX_CyberExpenses_RecordedByUserId", "CyberExpenses", "RecordedByUserId");
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropTable("CyberExpenses");
        migrationBuilder.DropTable("CyberPayments");
        migrationBuilder.DropTable("CyberShifts");
    }
}
