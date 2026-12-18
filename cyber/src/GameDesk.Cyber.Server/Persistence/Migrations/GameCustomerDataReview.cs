using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612180001_GameCustomerDataReview")]
public sealed class GameCustomerDataReview : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.AddColumn<bool>(
            name: "CustomerDataIsolationVerified",
            table: "CyberGameInstallations",
            type: "INTEGER",
            nullable: false,
            defaultValue: false);

        migrationBuilder.AddColumn<string>(
            name: "CustomerDataReviewNotes",
            table: "CyberGameInstallations",
            type: "TEXT",
            maxLength: 500,
            nullable: false,
            defaultValue: "");

        migrationBuilder.AddColumn<DateTimeOffset>(
            name: "CustomerDataReviewedAtUtc",
            table: "CyberGameInstallations",
            type: "TEXT",
            nullable: true);

        migrationBuilder.Sql(
            """
            CREATE TRIGGER TR_CyberGameInstallations_ReviewCheck_Insert
            BEFORE INSERT ON CyberGameInstallations
            WHEN NEW.CustomerDataIsolationVerified = 1
                 AND (length(trim(COALESCE(NEW.CustomerDataReviewNotes, ''))) < 30
                      OR NEW.CustomerDataReviewedAtUtc IS NULL)
            BEGIN
                SELECT RAISE(ABORT, 'A verified game requires review notes and a review timestamp.');
            END;
            """);

        migrationBuilder.Sql(
            """
            CREATE TRIGGER TR_CyberGameInstallations_ReviewCheck_Update
            BEFORE UPDATE OF CustomerDataIsolationVerified, CustomerDataReviewNotes, CustomerDataReviewedAtUtc
            ON CyberGameInstallations
            WHEN NEW.CustomerDataIsolationVerified = 1
                 AND (length(trim(COALESCE(NEW.CustomerDataReviewNotes, ''))) < 30
                      OR NEW.CustomerDataReviewedAtUtc IS NULL)
            BEGIN
                SELECT RAISE(ABORT, 'A verified game requires review notes and a review timestamp.');
            END;
            """);
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.Sql("DROP TRIGGER IF EXISTS TR_CyberGameInstallations_ReviewCheck_Update;");
        migrationBuilder.Sql("DROP TRIGGER IF EXISTS TR_CyberGameInstallations_ReviewCheck_Insert;");

        migrationBuilder.DropColumn(
            name: "CustomerDataReviewedAtUtc",
            table: "CyberGameInstallations");
        migrationBuilder.DropColumn(
            name: "CustomerDataReviewNotes",
            table: "CyberGameInstallations");
        migrationBuilder.DropColumn(
            name: "CustomerDataIsolationVerified",
            table: "CyberGameInstallations");
    }
}
