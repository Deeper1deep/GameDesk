using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612160005_GameLibrary")]
public sealed class GameLibrary : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.CreateTable(
            name: "CyberGames",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                Name = table.Column<string>(type: "TEXT", maxLength: 100, nullable: false),
                Description = table.Column<string>(type: "TEXT", maxLength: 500, nullable: false),
                Category = table.Column<string>(type: "TEXT", maxLength: 40, nullable: false),
                SortOrder = table.Column<int>(type: "INTEGER", nullable: false),
                IsEnabled = table.Column<bool>(type: "INTEGER", nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                UpdatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberGames", x => x.Id);
                table.CheckConstraint("CK_CyberGames_SortOrderNonNegative", "SortOrder >= 0");
            });

        migrationBuilder.CreateTable(
            name: "CyberGameInstallations",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                GameId = table.Column<Guid>(type: "TEXT", nullable: false),
                DeviceId = table.Column<Guid>(type: "TEXT", nullable: false),
                ExecutablePath = table.Column<string>(type: "TEXT", maxLength: 1024, nullable: false),
                WorkingDirectory = table.Column<string>(type: "TEXT", maxLength: 1024, nullable: false),
                Arguments = table.Column<string>(type: "TEXT", maxLength: 1024, nullable: false),
                IsEnabled = table.Column<bool>(type: "INTEGER", nullable: false),
                UpdatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberGameInstallations", x => x.Id);
                table.ForeignKey(
                    name: "FK_CyberGameInstallations_CyberGames_GameId",
                    column: x => x.GameId,
                    principalTable: "CyberGames",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Cascade);
                table.ForeignKey(
                    name: "FK_CyberGameInstallations_CyberDevices_DeviceId",
                    column: x => x.DeviceId,
                    principalTable: "CyberDevices",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Cascade);
            });

        migrationBuilder.CreateIndex(
            name: "IX_CyberGames_Name",
            table: "CyberGames",
            column: "Name",
            unique: true);
        migrationBuilder.CreateIndex(
            name: "IX_CyberGames_IsEnabled_SortOrder",
            table: "CyberGames",
            columns: new[] { "IsEnabled", "SortOrder" });
        migrationBuilder.CreateIndex(
            name: "IX_CyberGameInstallations_DeviceId_GameId",
            table: "CyberGameInstallations",
            columns: new[] { "DeviceId", "GameId" },
            unique: true);
        migrationBuilder.CreateIndex(
            name: "IX_CyberGameInstallations_DeviceId_IsEnabled",
            table: "CyberGameInstallations",
            columns: new[] { "DeviceId", "IsEnabled" });
        migrationBuilder.CreateIndex(
            name: "IX_CyberGameInstallations_GameId",
            table: "CyberGameInstallations",
            column: "GameId");
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropTable("CyberGameInstallations");
        migrationBuilder.DropTable("CyberGames");
    }
}