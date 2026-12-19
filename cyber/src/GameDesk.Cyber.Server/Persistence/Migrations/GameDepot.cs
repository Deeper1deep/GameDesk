using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace GameDesk.Cyber.Server.Persistence.Migrations;

[DbContext(typeof(CyberDbContext))]
[Migration("202612170001_GameDepot")]
public sealed class GameDepot : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.CreateTable(
            name: "CyberGameReleases",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                GameId = table.Column<Guid>(type: "TEXT", nullable: false),
                Version = table.Column<string>(type: "TEXT", maxLength: 64, nullable: false),
                Channel = table.Column<string>(type: "TEXT", maxLength: 16, nullable: false),
                PackageFileName = table.Column<string>(type: "TEXT", maxLength: 80, nullable: false),
                PackageSha256 = table.Column<string>(type: "TEXT", maxLength: 64, nullable: false),
                PackageSizeBytes = table.Column<long>(type: "INTEGER", nullable: false),
                ManifestJson = table.Column<string>(type: "TEXT", nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberGameReleases", x => x.Id);
                table.ForeignKey(
                    name: "FK_CyberGameReleases_CyberGames_GameId",
                    column: x => x.GameId,
                    principalTable: "CyberGames",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Cascade);
                table.CheckConstraint("CK_CyberGameReleases_PackageSizePositive", "PackageSizeBytes > 0");
            });

        migrationBuilder.CreateTable(
            name: "CyberGameDeployments",
            columns: table => new
            {
                Id = table.Column<Guid>(type: "TEXT", nullable: false),
                ReleaseId = table.Column<Guid>(type: "TEXT", nullable: false),
                DeviceId = table.Column<Guid>(type: "TEXT", nullable: false),
                Status = table.Column<string>(type: "TEXT", maxLength: 24, nullable: false),
                AttemptCount = table.Column<int>(type: "INTEGER", nullable: false),
                CreatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                UpdatedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: false),
                LeaseExpiresAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                CompletedAtUtc = table.Column<DateTimeOffset>(type: "TEXT", nullable: true),
                ResultMessage = table.Column<string>(type: "TEXT", maxLength: 240, nullable: true)
            },
            constraints: table =>
            {
                table.PrimaryKey("PK_CyberGameDeployments", x => x.Id);
                table.ForeignKey(
                    name: "FK_CyberGameDeployments_CyberGameReleases_ReleaseId",
                    column: x => x.ReleaseId,
                    principalTable: "CyberGameReleases",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Cascade);
                table.ForeignKey(
                    name: "FK_CyberGameDeployments_CyberDevices_DeviceId",
                    column: x => x.DeviceId,
                    principalTable: "CyberDevices",
                    principalColumn: "Id",
                    onDelete: ReferentialAction.Restrict);
                table.CheckConstraint("CK_CyberGameDeployments_AttemptCountNonNegative", "AttemptCount >= 0");
            });

        migrationBuilder.CreateIndex(
            name: "IX_CyberGameReleases_GameId_Version_Channel",
            table: "CyberGameReleases",
            columns: new[] { "GameId", "Version", "Channel" },
            unique: true);
        migrationBuilder.CreateIndex(
            name: "IX_CyberGameReleases_GameId_CreatedAtUtc",
            table: "CyberGameReleases",
            columns: new[] { "GameId", "CreatedAtUtc" });
        migrationBuilder.CreateIndex(
            name: "IX_CyberGameDeployments_ReleaseId_DeviceId",
            table: "CyberGameDeployments",
            columns: new[] { "ReleaseId", "DeviceId" },
            unique: true);
        migrationBuilder.CreateIndex(
            name: "IX_CyberGameDeployments_DeviceId_Status_CreatedAtUtc",
            table: "CyberGameDeployments",
            columns: new[] { "DeviceId", "Status", "CreatedAtUtc" });
        migrationBuilder.CreateIndex(
            name: "IX_CyberGameDeployments_Status_LeaseExpiresAtUtc",
            table: "CyberGameDeployments",
            columns: new[] { "Status", "LeaseExpiresAtUtc" });
    }

    protected override void Down(MigrationBuilder migrationBuilder)
    {
        migrationBuilder.DropTable("CyberGameDeployments");
        migrationBuilder.DropTable("CyberGameReleases");
    }
}
