using System.Net.Http.Headers;
using System.Security.Claims;
using System.Text.Encodings.Web;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.AspNetCore.Authentication;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;

namespace GameDesk.Cyber.Server.Security;

public sealed class CyberBearerHandler(
    IOptionsMonitor<AuthenticationSchemeOptions> options,
    ILoggerFactory logger,
    UrlEncoder encoder,
    CyberDbContext database,
    TimeProvider timeProvider)
    : AuthenticationHandler<AuthenticationSchemeOptions>(options, logger, encoder)
{
    protected override async Task<AuthenticateResult> HandleAuthenticateAsync()
    {
        if (!Request.Headers.TryGetValue("Authorization", out var headerValue) ||
            !AuthenticationHeaderValue.TryParse(headerValue.ToString(), out var header) ||
            !string.Equals(header.Scheme, "Bearer", StringComparison.OrdinalIgnoreCase) ||
            string.IsNullOrWhiteSpace(header.Parameter))
        {
            return AuthenticateResult.NoResult();
        }

        var tokenHash = CyberTokenHash.Hash(header.Parameter);
        var token = await database.ManagerTokens
            .AsNoTracking()
            .Include(x => x.User)
            .SingleOrDefaultAsync(x => x.TokenHash == tokenHash, Context.RequestAborted);

        if (token is null ||
            token.RevokedAtUtc is not null ||
            token.ExpiresAtUtc <= timeProvider.GetUtcNow() ||
            !token.User.IsEnabled)
        {
            return AuthenticateResult.Fail("Invalid or expired GameDesk session.");
        }

        var claims = new[]
        {
            new Claim(ClaimTypes.NameIdentifier, token.User.Id.ToString()),
            new Claim(ClaimTypes.Name, token.User.DisplayName),
            new Claim(ClaimTypes.Role, token.User.Role.ToString()),
            new Claim("cyber_token_id", token.Id.ToString())
        };

        var identity = new ClaimsIdentity(claims, Scheme.Name);
        return AuthenticateResult.Success(
            new AuthenticationTicket(new ClaimsPrincipal(identity), Scheme.Name));
    }
}