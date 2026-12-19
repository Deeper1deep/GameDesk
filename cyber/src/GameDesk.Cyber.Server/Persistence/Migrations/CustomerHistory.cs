using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612190001_CustomerHistory")]
public sealed class CustomerHistory : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.CreateTable(
            name: "CyberCustomers",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                Name = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                NormalizedName = table.Column<string>(type: "TEXT", maxLength: 120, nullable: false),
                PhoneNumber = table.Column<string>(type: "TEXT", maxLength: 40, nullable: true),
                NormalizedPhoneNumber = table.Column<string>(type: "TEXT", maxLength: 40, nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                LastSeenAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false)
            },
            constraints: table => table.PrimaryKey("PK_CyberCustomers", x => x.Id));

        migrationBuilder.AddColumn<Guid>(
            name: "CustomerId", table: "CyberSessions", type: "TEXT", nullable: true);

        migrationBuilder.CreateIndex(
            name: "IX_CyberCustomers_NormalizedName_NormalizedPhoneNumber",
            table: "CyberCustomers",
            columns: new[] { "NormalizedName", "NormalizedPhoneNumber" },
            unique: true);
        migrationBuilder.CreateIndex(
            name: "IX_CyberCustomers_LastSeenAtUtc",
            table: "CyberCustomers",
            column: "LastSeenAtUtc");
        migrationBuilder.CreateIndex(
            name: "IX_CyberSessions_CustomerId",
            table: "CyberSessions",
            column: "CustomerId");

        migrationBuilder.AddForeignKey(
            name: "FK_CyberSessions_CyberCustomers_CustomerId",
            table: "CyberSessions",
            column: "CustomerId",
            principalTable: "CyberCustomers",
            principalColumn: "Id",
            onDelete: ReferentialAction.SetNull);

        // Preserve existing named-customer history when upgrading databases.
        migrationBuilder.Sql("""
            INSERT INTO "CyberCustomers"
                ("Id", "Name", "NormalizedName", "PhoneNumber", "NormalizedPhoneNumber", "CreatedAtUtc", "LastSeenAtUtc")
            SELECT lower(hex(randomblob(16))), MIN(trim("CustomerName")),
                   upper(trim("CustomerName")), NULL, '',
                   MIN("StartedAtUtc"), MAX("StartedAtUtc")
            FROM "CyberSessions"
            WHERE "CustomerName" IS NOT NULL AND trim("CustomerName") <> ''
            GROUP BY upper(trim("CustomerName"));
            """);
        migrationBuilder.Sql("""
            UPDATE "CyberSessions"
            SET "CustomerId" = (
                SELECT c."Id" FROM "CyberCustomers" c
                WHERE c."NormalizedName" = upper(trim("CyberSessions"."CustomerName"))
                  AND c."NormalizedPhoneNumber" = ''
            )
            WHERE "CustomerName" IS NOT NULL AND trim("CustomerName") <> '';
            """);
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropForeignKey("FK_CyberSessions_CyberCustomers_CustomerId", "CyberSessions");
        migrationBuilder.DropIndex("IX_CyberSessions_CustomerId", "CyberSessions");
        migrationBuilder.DropColumn("CustomerId", "CyberSessions");
        migrationBuilder.DropTable("CyberCustomers");
    }
}
