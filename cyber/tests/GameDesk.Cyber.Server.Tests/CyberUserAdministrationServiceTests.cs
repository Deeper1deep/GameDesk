using Xunit;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Services;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Tests;

public sealed class CyberUserAdministrationServiceTests
{
    [Fact]
    public async Task OwnerCreatesCashierAndManagerCannotPromoteCashier()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var owner = CreateUser("owner", CyberUserRole.Owner);
        var manager = CreateUser("manager", CyberUserRole.Manager);
        database.Users.AddRange(owner, manager);
        await database.SaveChangesAsync();

        var service = new CyberUserAdministrationService(database, TimeProvider.System);
        var cashier = await service.CreateUserAsync(
            "cashier.1", "Cashier One", "a-secure-password-123", "Cashier",
            owner.Id, CancellationToken.None);

        Assert.Equal("Cashier", cashier.Role);
        Assert.True(cashier.IsEnabled);

        var forbidden = await Assert.ThrowsAsync<UserAdministrationException>(() =>
            service.CreateUserAsync(
                "manager.2", "Second Manager", "another-secure-password-123", "Manager",
                manager.Id, CancellationToken.None));
        Assert.Equal(UserAdministrationError.Forbidden, forbidden.Error);

        var audit = await service.GetAuditAsync(20, CancellationToken.None);
        var created = Assert.Single(audit.Where(x => x.Action == "user.created"));
        Assert.Contains("Cashier", created.DetailsJson);
        Assert.DoesNotContain("a-secure-password-123", created.DetailsJson);
        Assert.DoesNotContain("PasswordVerifier", created.DetailsJson);
    }

    [Fact]
    public async Task DisablingCashierRevokesExistingTokensAndAuditsTheActor()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var owner = CreateUser("owner", CyberUserRole.Owner);
        var cashier = CreateUser("cashier", CyberUserRole.Cashier);
        database.Users.AddRange(owner, cashier);
        database.ManagerTokens.Add(new CyberManagerToken
        {
            User = cashier,
            TokenHash = new string('A', 64),
            CreatedAtUtc = DateTimeOffset.UtcNow,
            ExpiresAtUtc = DateTimeOffset.UtcNow.AddHours(8)
        });
        await database.SaveChangesAsync();

        var service = new CyberUserAdministrationService(database, TimeProvider.System);
        var updated = await service.UpdateUserAsync(
            cashier.Id, cashier.DisplayName, "Cashier", false, owner.Id, CancellationToken.None);

        Assert.False(updated.IsEnabled);
        var token = await database.ManagerTokens.SingleAsync(x => x.UserId == cashier.Id);
        Assert.NotNull(token.RevokedAtUtc);

        var audit = await service.GetAuditAsync(20, CancellationToken.None);
        var entry = Assert.Single(audit.Where(x => x.Action == "user.updated"));
        Assert.Equal(owner.Id, entry.ActorUserId);
        Assert.Contains("activeTokensRevoked", entry.DetailsJson);
    }

    [Fact]
    public async Task LastEnabledOwnerCannotBeDisabledOrDemoted()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var owner = CreateUser("owner", CyberUserRole.Owner);
        database.Users.Add(owner);
        await database.SaveChangesAsync();

        var service = new CyberUserAdministrationService(database, TimeProvider.System);
        var disabled = await Assert.ThrowsAsync<UserAdministrationException>(() =>
            service.UpdateUserAsync(
                owner.Id, owner.DisplayName, "Owner", false, owner.Id, CancellationToken.None));
        Assert.Equal(UserAdministrationError.LastEnabledOwner, disabled.Error);

        var demoted = await Assert.ThrowsAsync<UserAdministrationException>(() =>
            service.UpdateUserAsync(
                owner.Id, owner.DisplayName, "Cashier", true, owner.Id, CancellationToken.None));
        Assert.Equal(UserAdministrationError.LastEnabledOwner, demoted.Error);
    }

    [Fact]
    public async Task ManagerOnlySeesCashierAccountsAndCannotResetOwnPassword()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        var options = new DbContextOptionsBuilder<CyberDbContext>().UseSqlite(connection).Options;
        await using var database = new CyberDbContext(options);
        await database.Database.EnsureCreatedAsync();

        var owner = CreateUser("owner", CyberUserRole.Owner);
        var manager = CreateUser("manager", CyberUserRole.Manager);
        var cashier = CreateUser("cashier", CyberUserRole.Cashier);
        database.Users.AddRange(owner, manager, cashier);
        await database.SaveChangesAsync();

        var service = new CyberUserAdministrationService(database, TimeProvider.System);
        var visible = await service.GetUsersAsync(manager.Id, CancellationToken.None);
        Assert.Single(visible);
        Assert.Equal("Cashier", visible[0].Role);

        var reset = await Assert.ThrowsAsync<UserAdministrationException>(() =>
            service.ResetPasswordAsync(
                manager.Id, "new-secure-password-123", manager.Id, CancellationToken.None));
        Assert.Equal(UserAdministrationError.Forbidden, reset.Error);
    }

    private static CyberUser CreateUser(string name, CyberUserRole role) => new()
    {
        UserName = name,
        NormalizedUserName = name.ToUpperInvariant(),
        DisplayName = name,
        PasswordVerifier = "test-only-verifier",
        Role = role,
        IsEnabled = true
    };
}
