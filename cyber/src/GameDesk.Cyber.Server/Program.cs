using System.Globalization;
using System.Net;
using System.Security.Claims;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Threading.RateLimiting;
using GameDesk.Cyber.Server;
using GameDesk.Cyber.Server.Contracts;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Devices;
using GameDesk.Cyber.Server.Persistence;
using GameDesk.Cyber.Server.Security;
using GameDesk.Cyber.Domain.Sessions;
using GameDesk.Cyber.Server.Services;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.AspNetCore.RateLimiting;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Hosting;

var startupDataRoot = Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData);
if (string.IsNullOrWhiteSpace(startupDataRoot))
    startupDataRoot = AppContext.BaseDirectory;
var startupLogPath = Path.Combine(startupDataRoot, "GameDesk", "Cyber", "Logs", "service-startup.log");
var startupComplete = false;
var writingStartupLog = false;

void WriteStartupDiagnostic(string source, Exception exception)
{
    if (writingStartupLog)
        return;

    writingStartupLog = true;
    try
    {
        Directory.CreateDirectory(Path.GetDirectoryName(startupLogPath)!);
        var entry = $"{DateTimeOffset.UtcNow:O} {source}{Environment.NewLine}" +
                    $"Type: {exception.GetType().FullName}{Environment.NewLine}" +
                    $"Message: {exception.Message}{Environment.NewLine}" +
                    $"Stack trace:{Environment.NewLine}{exception.StackTrace}{Environment.NewLine}" +
                    $"Full exception:{Environment.NewLine}{exception}{Environment.NewLine}{Environment.NewLine}";
        File.AppendAllText(startupLogPath, entry, Encoding.UTF8);
    }
    catch
    {
        // Startup diagnostics must never hide the original service failure.
    }
    finally
    {
        writingStartupLog = false;
    }
}

AppDomain.CurrentDomain.FirstChanceException += (_, eventArgs) =>
{
    if (!startupComplete)
        WriteStartupDiagnostic("First-chance exception during startup", eventArgs.Exception);
};
AppDomain.CurrentDomain.UnhandledException += (_, eventArgs) =>
{
    if (eventArgs.ExceptionObject is Exception exception)
        WriteStartupDiagnostic("Unhandled exception", exception);
    else
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(startupLogPath)!);
            File.AppendAllText(startupLogPath,
                $"{DateTimeOffset.UtcNow:O} Unhandled non-Exception object: {eventArgs.ExceptionObject}{Environment.NewLine}",
                Encoding.UTF8);
        }
        catch
        {
            // Startup diagnostics must never hide the original service failure.
        }
    }
};

var builder = WebApplication.CreateBuilder(new WebApplicationOptions
{
    Args = args,
    ContentRootPath = AppContext.BaseDirectory
});
builder.Host.UseWindowsService(options =>
{
    options.ServiceName = "GameDeskCyberServer";
});
builder.Configuration.AddEnvironmentVariables(prefix: "GameDesk__");

var dataRoot = OperatingSystem.IsWindows()
    ? Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData)
    : Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);

if (string.IsNullOrWhiteSpace(dataRoot))
    dataRoot = AppContext.BaseDirectory;

var cyberDataDirectory = Path.Combine(dataRoot, "GameDesk", "Cyber");
Directory.CreateDirectory(cyberDataDirectory);

var defaultDatabasePath = Path.Combine(cyberDataDirectory, "gamedesk-cyber.db");
var gameDepotDirectory = builder.Configuration["GameDepot:RootPath"];
if (string.IsNullOrWhiteSpace(gameDepotDirectory))
    gameDepotDirectory = Path.Combine(cyberDataDirectory, "GameDepot");
Directory.CreateDirectory(gameDepotDirectory);

const long maximumUploadBytes = 20L * 1024 * 1024 * 1024;
var configuredNetworkMode = builder.Configuration["Cyber:Network:Mode"]?.Trim();
var lanNetworkMode = string.Equals(configuredNetworkMode, "Lan", StringComparison.OrdinalIgnoreCase);
if (!string.IsNullOrWhiteSpace(configuredNetworkMode) &&
    !lanNetworkMode &&
    !string.Equals(configuredNetworkMode, "Loopback", StringComparison.OrdinalIgnoreCase))
{
    throw new InvalidOperationException("GameDesk Cyber network mode must be 'Loopback' or 'Lan'.");
}

var networkPort = CyberNetworkOptions.FromConfiguration(builder.Configuration).SafePort;

var lanServerCertificate = lanNetworkMode
    ? LoadLanServerCertificate(builder.Configuration["Cyber:Tls:CertificateThumbprint"] ?? string.Empty)
    : null;

builder.WebHost.ConfigureKestrel(options =>
{
    options.Limits.MaxRequestBodySize = maximumUploadBytes;

    if (lanNetworkMode)
    {
        // LAN mode is HTTPS-only. There is deliberately no parallel HTTP listener.
        options.ListenAnyIP(networkPort, endpoint => endpoint.UseHttps(lanServerCertificate!));
    }
    else
    {
        // Safe default for development and first-run setup.
        options.ListenLocalhost(networkPort);
    }
});
builder.Services.Configure<FormOptions>(options => options.MultipartBodyLengthLimit = maximumUploadBytes);

var configuredConnectionString = builder.Configuration.GetConnectionString("CyberDatabase");
var connectionString = !string.IsNullOrWhiteSpace(configuredConnectionString)
    ? configuredConnectionString
    : $"Data Source={defaultDatabasePath};Foreign Keys=True;Pooling=True";

builder.Services.AddSingleton(CyberNetworkOptions.FromConfiguration(builder.Configuration));
builder.Services.AddProblemDetails();
builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddDbContext<CyberDbContext>(options => options.UseSqlite(connectionString));
builder.Services.AddScoped<CyberManagerAuthService>();
builder.Services.AddScoped<CyberDevicePairingService>();
builder.Services.AddScoped<CyberSessionService>();
builder.Services.AddScoped<CyberCheckoutService>();
builder.Services.AddScoped<CyberReportingService>();
builder.Services.AddScoped<CyberUserAdministrationService>();
builder.Services.AddScoped<CyberDeviceCommandService>();
builder.Services.AddScoped<CyberGameService>();
builder.Services.Configure<GameDepotOptions>(builder.Configuration.GetSection("GameDepot"));
builder.Services.AddSingleton(new GameDepotStorage(gameDepotDirectory));
builder.Services.AddScoped<CyberGameDepotService>();
builder.Services.AddSingleton<ITimeSource, ServerTimeSource>();
builder.Services.AddHostedService<CyberDevicePresenceWorker>();
builder.Services.AddHostedService<CyberSessionExpiryWorker>();
builder.Services.AddHostedService<CyberSessionCleanupMonitor>();

builder.Services
    .AddAuthentication("CyberBearer")
    .AddScheme<AuthenticationSchemeOptions, CyberBearerHandler>("CyberBearer", _ => { });

builder.Services.AddAuthorization(options =>
{
    options.AddPolicy("ShopManagers", policy => policy.RequireRole("Owner", "Manager"));
    options.AddPolicy("ShopStaff", policy => policy.RequireRole("Owner", "Manager", "Cashier"));
});

builder.Services.AddRateLimiter(options =>
{
    options.RejectionStatusCode = StatusCodes.Status429TooManyRequests;
    options.OnRejected = async (context, cancellationToken) =>
    {
        // Fixed-window leases do not always expose RetryAfter metadata. The policies
        // in this server all use a one-minute window, so fall back to 60 seconds.
        var retrySeconds = 60;
        if (context.Lease.TryGetMetadata(MetadataName.RetryAfter, out var retryAfter))
            retrySeconds = Math.Max(1, (int)Math.Ceiling(retryAfter.TotalSeconds));

        context.HttpContext.Response.Headers["Retry-After"] =
            retrySeconds.ToString(CultureInfo.InvariantCulture);

        await context.HttpContext.Response.WriteAsJsonAsync(
            new { error = "rate-limit-exceeded" }, cancellationToken);
    };

    options.AddPolicy("SensitiveApi", context =>
        RateLimitPartition.GetFixedWindowLimiter(
            context.Connection.RemoteIpAddress?.ToString() ?? "unknown",
            _ => new FixedWindowRateLimiterOptions
            {
                PermitLimit = 5,
                Window = TimeSpan.FromMinutes(1),
                QueueLimit = 0,
                AutoReplenishment = true
            }));
    // Pairing is protected by short-lived, one-time invitations. A shop may
    // legitimately enroll dozens of PCs from the same public IP during setup.
    options.AddPolicy("DeviceEnrollment", context =>
        RateLimitPartition.GetFixedWindowLimiter(
            context.Connection.RemoteIpAddress?.ToString() ?? "unknown",
            _ => new FixedWindowRateLimiterOptions
            {
                PermitLimit = 120,
                Window = TimeSpan.FromMinutes(1),
                QueueLimit = 0,
                AutoReplenishment = true
            }));

    // Agent traffic is keyed by a SHA-256 fingerprint of its bearer credential,
    // not by the shop's shared NAT address. The raw credential is never retained
    // as the partition key.
    options.AddPolicy("AgentPolling", context =>
        RateLimitPartition.GetFixedWindowLimiter(
            GetDeviceCredentialPartitionKey(context),
            _ => new FixedWindowRateLimiterOptions
            {
                PermitLimit = 120,
                Window = TimeSpan.FromMinutes(1),
                QueueLimit = 0,
                AutoReplenishment = true
            }));
    options.AddPolicy("AgentMutation", context =>
        RateLimitPartition.GetFixedWindowLimiter(
            GetDeviceCredentialPartitionKey(context),
            _ => new FixedWindowRateLimiterOptions
            {
                PermitLimit = 30,
                Window = TimeSpan.FromMinutes(1),
                QueueLimit = 0,
                AutoReplenishment = true
            }));
});

var app = builder.Build();

await using (var startupScope = app.Services.CreateAsyncScope())
{
    var database = startupScope.ServiceProvider.GetRequiredService<CyberDbContext>();
    await database.Database.MigrateAsync();
}

app.UseExceptionHandler();
app.Use(async (context, next) =>
{
    var path = context.Request.Path;
    var isCompatibilityHandshake = string.Equals(path.Value, "/api/v1/agent/compatibility", StringComparison.OrdinalIgnoreCase);
    var isAgentApi = path.StartsWithSegments("/api/v1/agent") ||
        string.Equals(path.Value, "/api/v1/devices/enroll", StringComparison.OrdinalIgnoreCase) ||
        string.Equals(path.Value, "/api/v1/devices/heartbeat", StringComparison.OrdinalIgnoreCase);

    if (isAgentApi)
    {
        context.Response.Headers[CyberAgentCompatibility.SupportedApiVersionHeader] =
            CyberAgentCompatibility.SupportedApiVersion;
        context.Response.Headers[CyberAgentCompatibility.MinimumApiVersionHeader] =
            CyberAgentCompatibility.MinimumSupportedApiVersion;

        var agentVersion = context.Request.Headers[CyberAgentCompatibility.AgentVersionHeader].ToString();
        var apiVersion = context.Request.Headers[CyberAgentCompatibility.ApiVersionHeader].ToString();
        var hasNegotiated = !string.IsNullOrWhiteSpace(agentVersion) &&
                            !string.IsNullOrWhiteSpace(apiVersion);

        if (!isCompatibilityHandshake && !hasNegotiated)
        {
            var logger = context.RequestServices
                .GetRequiredService<ILoggerFactory>()
                .CreateLogger("AgentCompatibility");
            logger.LogWarning(
                "Legacy Agent request accepted without version negotiation. AgentVersion={AgentVersion}, ServerVersion={ServerVersion}, SupportedApiVersion={SupportedApiVersion}, MinimumApiVersion={MinimumApiVersion}, Path={Path}",
                string.IsNullOrWhiteSpace(agentVersion) ? "unknown" : agentVersion,
                CyberAgentCompatibility.ServerVersion,
                CyberAgentCompatibility.SupportedApiVersion,
                CyberAgentCompatibility.MinimumSupportedApiVersion,
                path.Value);
        }
        else if (!isCompatibilityHandshake && CyberAgentCompatibility.ShouldRejectNegotiatedRequest(agentVersion, apiVersion))
        {
            context.Response.StatusCode = StatusCodes.Status426UpgradeRequired;
            await context.Response.WriteAsJsonAsync(new
            {
                error = "agent-api-version-incompatible",
                message = $"This server supports Agent API version {CyberAgentCompatibility.SupportedApiVersion} (minimum {CyberAgentCompatibility.MinimumSupportedApiVersion}), but this Agent uses API version {apiVersion}. Update the Agent or install a compatible server.",
                serverVersion = CyberAgentCompatibility.ServerVersion,
                serverApiVersion = CyberAgentCompatibility.SupportedApiVersion,
                minimumServerApiVersion = CyberAgentCompatibility.MinimumSupportedApiVersion,
                agentVersion,
                agentApiVersion = apiVersion
            });
            return;
        }
    }

    await next();
});
app.Use(async (context, next) =>
{
    // Credentials and device tokens must never cross a LAN in clear text.
    // HTTP remains available on loopback only until TLS provisioning is complete.
    if (!IsLoopback(context.Connection.RemoteIpAddress) && !context.Request.IsHttps)
    {
        context.Response.StatusCode = StatusCodes.Status400BadRequest;
        await context.Response.WriteAsJsonAsync(new { error = "https-required" });
        return;
    }

    await next();
});
app.UseRateLimiter();
app.UseAuthentication();
app.UseAuthorization();

app.MapPost("/api/v1/agent/compatibility", (
    AgentCompatibilityRequest request,
    ILoggerFactory loggerFactory) =>
{
    var logger = loggerFactory.CreateLogger("AgentCompatibility");
    var serverVersion = CyberAgentCompatibility.ServerVersion;
    if (!CyberAgentCompatibility.IsApiVersionCompatible(request.ApiVersion))
    {
        var message = $"Agent '{request.AgentVersion}' uses API version '{request.ApiVersion}', but this server supports API version '{CyberAgentCompatibility.SupportedApiVersion}'. Update the Agent or install a compatible server.";
        logger.LogWarning(
            "Agent/server compatibility rejected. AgentVersion={AgentVersion}, AgentApiVersion={AgentApiVersion}, ServerVersion={ServerVersion}, ServerApiVersion={ServerApiVersion}",
            request.AgentVersion, request.ApiVersion, serverVersion, CyberAgentCompatibility.SupportedApiVersion);
        return Results.Json(new
        {
            compatible = false,
            error = "agent-api-version-incompatible",
            message,
            agentVersion = request.AgentVersion,
            agentApiVersion = request.ApiVersion,
            serverVersion,
            serverApiVersion = CyberAgentCompatibility.SupportedApiVersion
        }, statusCode: StatusCodes.Status426UpgradeRequired);
    }

    logger.LogInformation(
        "Agent/server compatibility negotiated. AgentVersion={AgentVersion}, AgentApiVersion={AgentApiVersion}, ServerVersion={ServerVersion}, ServerApiVersion={ServerApiVersion}",
        request.AgentVersion, request.ApiVersion, serverVersion, CyberAgentCompatibility.SupportedApiVersion);
    return Results.Ok(new
    {
        compatible = true,
        agentVersion = request.AgentVersion,
        agentApiVersion = request.ApiVersion,
        serverVersion,
        serverApiVersion = CyberAgentCompatibility.SupportedApiVersion
    });
}).RequireRateLimiting("AgentMutation");

app.MapGet("/health/live", () => Results.Ok(new
{
    service = "GameDesk Cyber Server",
    status = "live"
}));

app.MapGet("/health/ready", async (CyberDbContext database, CancellationToken cancellationToken) =>
{
    var canConnect = await database.Database.CanConnectAsync(cancellationToken);
    return canConnect
        ? Results.Ok(new { service = "GameDesk Cyber Server", status = "ready" })
        : Results.StatusCode(StatusCodes.Status503ServiceUnavailable);
});

// First-run owner setup uses a one-time secret supplied via
// GameDesk__Cyber__BootstrapSecret. Remote Manager workstations can provision the
// owner over HTTPS; loopback HTTP remains available for local server setup.
app.MapPost("/api/v1/auth/bootstrap", async (
    BootstrapRequest request,
    CyberManagerAuthService auth,
    CancellationToken cancellationToken) =>
{
    var result = await auth.BootstrapAsync(
        request.BootstrapSecret,
        request.UserName,
        request.DisplayName,
        request.Password,
        cancellationToken);

    return result switch
    {
        BootstrapResult.Created => Results.Created("/api/v1/auth/me", new { status = "owner-created" }),
        BootstrapResult.SecretNotConfigured => Results.Problem(
            title: "Initial setup is not configured.",
            statusCode: StatusCodes.Status503ServiceUnavailable),
        BootstrapResult.AlreadyBootstrapped => Results.Conflict(new { error = "already-bootstrapped" }),
        BootstrapResult.InvalidRequest => Results.BadRequest(new { error = "invalid-setup-input" }),
        _ => Results.Unauthorized()
    };
}).RequireRateLimiting("SensitiveApi");

app.MapPost("/api/v1/auth/login", async (
    LoginRequest request,
    CyberManagerAuthService auth,
    CancellationToken cancellationToken) =>
{
    var result = await auth.LoginAsync(request.UserName, request.Password, cancellationToken);
    return result is null ? Results.Unauthorized() : Results.Ok(result);
}).RequireRateLimiting("SensitiveApi");

app.MapGet("/api/v1/auth/me", (ClaimsPrincipal user) => Results.Ok(new
{
    userId = user.FindFirstValue(ClaimTypes.NameIdentifier),
    displayName = user.Identity?.Name,
    role = user.FindFirstValue(ClaimTypes.Role)
})).RequireAuthorization();

app.MapPost("/api/v1/auth/logout", async (
    ClaimsPrincipal user,
    CyberManagerAuthService auth,
    CancellationToken cancellationToken) =>
{
    if (!Guid.TryParse(user.FindFirstValue(ClaimTypes.NameIdentifier), out var userId) ||
        !Guid.TryParse(user.FindFirstValue("cyber_token_id"), out var tokenId))
        return Results.Unauthorized();

    await auth.RevokeTokenAsync(userId, tokenId, cancellationToken);
    return Results.NoContent();
}).RequireAuthorization();

app.MapGet("/api/v1/users", async (
    ClaimsPrincipal user,
    CyberUserAdministrationService users,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await users.GetUsersAsync(actorId, cancellationToken));
    }
    catch (UserAdministrationException exception)
    {
        return MapUserAdministrationError(exception);
    }
}).RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/users", async (
    CreateCyberUserRequest request,
    ClaimsPrincipal user,
    CyberUserAdministrationService users,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        var created = await users.CreateUserAsync(
            request.UserName, request.DisplayName, request.Password,
            request.Role, actorId, cancellationToken);
        return Results.Created($"/api/v1/users/{created.Id:D}", created);
    }
    catch (UserAdministrationException exception)
    {
        return MapUserAdministrationError(exception);
    }
}).RequireAuthorization("ShopManagers");

app.MapPut("/api/v1/users/{userId:guid}", async (
    Guid userId,
    UpdateCyberUserRequest request,
    ClaimsPrincipal user,
    CyberUserAdministrationService users,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await users.UpdateUserAsync(
            userId, request.DisplayName, request.Role, request.IsEnabled,
            actorId, cancellationToken));
    }
    catch (UserAdministrationException exception)
    {
        return MapUserAdministrationError(exception);
    }
}).RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/users/{userId:guid}/password", async (
    Guid userId,
    ResetCyberUserPasswordRequest request,
    ClaimsPrincipal user,
    CyberUserAdministrationService users,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        await users.ResetPasswordAsync(userId, request.NewPassword, actorId, cancellationToken);
        return Results.NoContent();
    }
    catch (UserAdministrationException exception)
    {
        return MapUserAdministrationError(exception);
    }
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/audit", async (
    int? take,
    CyberUserAdministrationService users,
    CancellationToken cancellationToken) =>
    Results.Ok(await users.GetAuditAsync(take ?? 100, cancellationToken)))
    .RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/devices", async (
    CyberDbContext database,
    CancellationToken cancellationToken) =>
{
    var devices = await database.Devices
        .AsNoTracking()
        .OrderBy(x => x.DisplayName)
        .Select(x => new DeviceSummaryResponse(
            x.Id,
            x.DeviceCode,
            x.DisplayName,
            x.MachineName,
            x.OperatingSystem,
            x.AgentVersion,
            x.LauncherVersion,
            x.Status.ToString(),
            x.LastSeenAtUtc,
            x.CpuUsagePercent,
            x.MemoryUsedBytes,
            x.MemoryTotalBytes,
            x.FreeDiskBytes,
            x.SessionCleanupPending,
            x.SessionCleanupPendingSinceUtc,
            x.SessionCleanupStalledAtUtc,
            x.SessionCleanupLastError))
        .ToListAsync(cancellationToken);

    return Results.Ok(devices);
}).RequireAuthorization();

app.MapPut("/api/v1/devices/{deviceId:guid}/maintenance", async (
    Guid deviceId,
    SetDeviceMaintenanceRequest request,
    CyberDbContext database,
    TimeProvider timeProvider,
    CancellationToken cancellationToken) =>
{
    await using var transaction = await database.Database.BeginTransactionAsync(
        System.Data.IsolationLevel.Serializable, cancellationToken);

    var device = await database.Devices.SingleOrDefaultAsync(
        x => x.Id == deviceId && x.IsEnabled, cancellationToken);
    if (device is null)
        return Results.NotFound(new { error = "device-not-found" });

    if (request.Enabled)
    {
        if (device.Status == CyberDeviceStatus.PendingApproval)
            return Results.Conflict(new { error = "device-not-enrolled" });

        var hasActiveSession = await database.Sessions.AnyAsync(
            x => x.DeviceId == deviceId &&
                 (x.Status == CyberSessionStatus.Running || x.Status == CyberSessionStatus.Paused),
            cancellationToken);

        if (device.Status == CyberDeviceStatus.Busy || hasActiveSession)
            return Results.Conflict(new { error = "end-active-session-before-maintenance" });

        device.Status = CyberDeviceStatus.Maintenance;
    }
    else if (device.Status == CyberDeviceStatus.Maintenance)
    {
        // Match the device-presence worker's 45-second online threshold.
        var onlineCutoff = timeProvider.GetUtcNow().Subtract(TimeSpan.FromSeconds(45));
        device.Status = device.LastSeenAtUtc is { } lastSeen && lastSeen >= onlineCutoff
            ? CyberDeviceStatus.Online
            : CyberDeviceStatus.Offline;
    }

    await database.SaveChangesAsync(cancellationToken);
    await transaction.CommitAsync(cancellationToken);

    return Results.Ok(new SetDeviceMaintenanceResponse(
        device.Id,
        device.Status == CyberDeviceStatus.Maintenance,
        device.Status.ToString()));
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/devices/{deviceId:guid}/commands", async (
    Guid deviceId,
    CyberDeviceCommandService commands,
    CancellationToken cancellationToken) =>
    Results.Ok(await commands.GetRecentAsync(deviceId, cancellationToken)))
    .RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/devices/{deviceId:guid}/commands", async (
    Guid deviceId,
    QueueCyberCommandRequest request,
    ClaimsPrincipal user,
    CyberDeviceCommandService commands,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();

    try
    {
        return Results.Ok(await commands.QueueAsync(deviceId, request, actorId, cancellationToken));
    }
    catch (CyberCommandException exception)
    {
        return MapCyberCommandError(exception);
    }
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/games", async (
    CyberGameService games,
    CancellationToken cancellationToken) =>
    Results.Ok(await games.GetCatalogAsync(cancellationToken)))
    .RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/games", async (
    SaveCyberGameRequest request,
    CyberGameService games,
    CancellationToken cancellationToken) =>
{
    try
    {
        return Results.Created(
            "/api/v1/games",
            await games.CreateAsync(request, cancellationToken));
    }
    catch (Exception exception) when (exception is ArgumentException or InvalidOperationException)
    {
        return Results.BadRequest(new { error = exception.Message });
    }
}).RequireAuthorization("ShopManagers");

app.MapPut("/api/v1/games/{gameId:guid}", async (
    Guid gameId,
    SaveCyberGameRequest request,
    CyberGameService games,
    CancellationToken cancellationToken) =>
{
    try
    {
        var updated = await games.UpdateAsync(gameId, request, cancellationToken);
        return updated is null ? Results.NotFound() : Results.Ok(updated);
    }
    catch (Exception exception) when (exception is ArgumentException or InvalidOperationException)
    {
        return Results.BadRequest(new { error = exception.Message });
    }
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/devices/{deviceId:guid}/games/installations", async (
    Guid deviceId,
    CyberGameService games,
    CancellationToken cancellationToken) =>
    Results.Ok(await games.GetDeviceInstallationsAsync(deviceId, cancellationToken)))
    .RequireAuthorization("ShopManagers");

app.MapPut("/api/v1/devices/{deviceId:guid}/games/{gameId:guid}/installation", async (
    Guid deviceId,
    Guid gameId,
    SaveCyberGameInstallationRequest request,
    CyberGameService games,
    CancellationToken cancellationToken) =>
{
    try
    {
        var saved = await games.SaveInstallationAsync(deviceId, gameId, request, cancellationToken);
        return saved is null ? Results.NotFound() : Results.Ok(saved);
    }
    catch (ArgumentException exception)
    {
        return Results.BadRequest(new { error = exception.Message });
    }
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/games/{gameId:guid}/releases", async (
    Guid gameId,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
    Results.Ok(await depot.GetReleasesAsync(gameId, cancellationToken)))
    .RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/games/{gameId:guid}/releases", async (
    Guid gameId,
    HttpRequest request,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
{
    if (!request.HasFormContentType)
        return Results.BadRequest(new { error = "multipart-form-required" });

    try
    {
        var form = await request.ReadFormAsync(cancellationToken);
        var package = form.Files.GetFile("package");
        if (package is null || package.Length <= 0)
            return Results.BadRequest(new { error = "game-package-required" });

        await using var stream = package.OpenReadStream();
        var release = await depot.CreateReleaseAsync(
            gameId,
            form["version"].ToString(),
            string.IsNullOrWhiteSpace(form["channel"].ToString()) ? "stable" : form["channel"].ToString(),
            stream,
            package.Length,
            cancellationToken);

        return release is null ? Results.NotFound() : Results.Created(
            $"/api/v1/games/{gameId:D}/releases/{release.ReleaseId:D}", release);
    }
    catch (Exception exception) when (exception is ArgumentException or InvalidDataException or InvalidOperationException or IOException)
    {
        return Results.BadRequest(new { error = exception.Message });
    }
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/games/{gameId:guid}/deployments", async (
    Guid gameId,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
    Results.Ok(await depot.GetDeploymentsAsync(gameId, cancellationToken)))
    .RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/games/{gameId:guid}/releases/{releaseId:guid}/deploy", async (
    Guid gameId,
    Guid releaseId,
    DeployCyberGameReleaseRequest request,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
{
    try
    {
        return Results.Ok(await depot.DeployReleaseAsync(
            gameId, releaseId, request.DeviceIds, cancellationToken));
    }
    catch (InvalidOperationException exception)
    {
        return Results.BadRequest(new { error = exception.Message });
    }
}).RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/devices/pairing-invitations", async (
    ClaimsPrincipal user,
    CyberDevicePairingService pairing,
    CancellationToken cancellationToken) =>
{
    if (!Guid.TryParse(user.FindFirstValue(ClaimTypes.NameIdentifier), out var userId))
        return Results.Unauthorized();

    var code = await pairing.CreatePairingInvitationAsync(userId, cancellationToken);
    return Results.Ok(new PairingInvitationResponse(code, DateTimeOffset.UtcNow.AddMinutes(5)));
}).RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/devices/enroll", async (
    DeviceEnrollmentRequest request,
    CyberDevicePairingService pairing,
    CancellationToken cancellationToken) =>
{
    var enrolled = await pairing.EnrollAsync(request, cancellationToken);
    return enrolled is null
        ? Results.Unauthorized()
        : Results.Json(enrolled, statusCode: StatusCodes.Status201Created);
}).RequireRateLimiting("DeviceEnrollment");

app.MapPost("/api/v1/devices/heartbeat", async (
    DeviceHeartbeatRequest request,
    HttpContext context,
    CyberDevicePairingService pairing,
    CancellationToken cancellationToken) =>
{
    var authorization = context.Request.Headers["Authorization"].ToString();
    var credential = authorization.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase)
        ? authorization["Bearer ".Length..].Trim()
        : string.Empty;

    var accepted = await pairing.RecordHeartbeatAsync(credential, request, cancellationToken);
    return accepted ? Results.NoContent() : Results.Unauthorized();
}).RequireRateLimiting("AgentMutation");

app.MapGet("/api/v1/agent/commands/next", async (
    HttpContext context,
    CyberDeviceCommandService commands,
    CancellationToken cancellationToken) =>
{
    var result = await commands.ClaimNextAsync(ReadBearerCredential(context), cancellationToken);
    if (!result.Authorized)
        return Results.Unauthorized();
    return result.Command is null ? Results.NoContent() : Results.Ok(result.Command);
}).RequireRateLimiting("AgentPolling");

app.MapPost("/api/v1/agent/commands/{commandId:guid}/complete", async (
    Guid commandId,
    CompleteCyberCommandRequest request,
    HttpContext context,
    CyberDeviceCommandService commands,
    CancellationToken cancellationToken) =>
{
    var accepted = await commands.CompleteAsync(
        ReadBearerCredential(context), commandId, request, cancellationToken);
    return accepted ? Results.NoContent() : Results.Unauthorized();
}).RequireRateLimiting("AgentMutation");

app.MapGet("/api/v1/agent/deployments/next", async (
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var deployment = await depot.ClaimNextDeploymentAsync(deviceId.Value, cancellationToken);
    return deployment is null ? Results.NoContent() : Results.Ok(deployment);
}).RequireRateLimiting("AgentPolling");

app.MapPost("/api/v1/agent/deployments/{deploymentId:guid}/lease", async (
    Guid deploymentId,
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var renewed = await depot.RenewDeploymentLeaseAsync(
        deviceId.Value, deploymentId, cancellationToken);
    return renewed ? Results.NoContent() : Results.Conflict(new { error = "deployment-lease-expired" });
}).RequireRateLimiting("AgentMutation");

app.MapGet("/api/v1/agent/deployments/{deploymentId:guid}/package", async (
    Guid deploymentId,
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var packagePath = await depot.GetAuthorizedPackagePathAsync(
        deviceId.Value, deploymentId, cancellationToken);
    return packagePath is null
        ? Results.NotFound()
        : Results.File(packagePath, "application/zip", enableRangeProcessing: true);
}).RequireRateLimiting("AgentPolling");

app.MapPost("/api/v1/agent/deployments/{deploymentId:guid}/complete", async (
    Guid deploymentId,
    CompleteCyberGameDeploymentRequest request,
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var accepted = await depot.CompleteDeploymentAsync(
        deviceId.Value, deploymentId, request, cancellationToken);
    return accepted ? Results.NoContent() : Results.NotFound();
}).RequireRateLimiting("AgentMutation");

app.MapPost("/api/v1/agent/deployments/{deploymentId:guid}/defer", async (
    Guid deploymentId,
    CompleteCyberGameDeploymentRequest request,
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberGameDepotService depot,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var accepted = await depot.DeferDeploymentAsync(
        deviceId.Value, deploymentId, request.ResultMessage, cancellationToken);
    return accepted ? Results.NoContent() : Results.NotFound();
}).RequireRateLimiting("AgentMutation");

app.MapPost("/api/v1/agent/session-cleanup/complete", async (
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberDbContext database,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var device = await database.Devices.SingleOrDefaultAsync(
        x => x.Id == deviceId.Value, cancellationToken);
    if (device is null)
        return Results.NotFound();

    device.SessionCleanupPending = false;
    device.SessionCleanupPendingSinceUtc = null;
    device.SessionCleanupStalledAtUtc = null;
    device.SessionCleanupLastError = null;
    device.SessionCleanupOverrideAtUtc = null;
    device.SessionCleanupOverrideReason = null;
    await database.SaveChangesAsync(cancellationToken);
    return Results.NoContent();
}).RequireRateLimiting("AgentMutation");

app.MapPost("/api/v1/agent/session-cleanup/failure", async (
    HttpContext context,
    ReportAgentSessionCleanupFailureRequest request,
    CyberDevicePairingService pairing,
    CyberDbContext database,
    TimeProvider timeProvider,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var reason = request.Reason?.Trim() ?? string.Empty;
    if (reason.Length is < 3 or > 1000)
        return Results.BadRequest(new { error = "cleanup-failure-reason-invalid" });

    var device = await database.Devices.SingleOrDefaultAsync(
        x => x.Id == deviceId.Value, cancellationToken);
    if (device is null)
        return Results.NotFound();

    var now = timeProvider.GetUtcNow();
    device.SessionCleanupPending = true;
    device.SessionCleanupPendingSinceUtc ??= now;
    device.SessionCleanupLastError = reason;
    if (now - device.SessionCleanupPendingSinceUtc.Value >= TimeSpan.FromMinutes(15))
        device.SessionCleanupStalledAtUtc ??= now;

    await database.SaveChangesAsync(cancellationToken);
    return Results.NoContent();
}).RequireRateLimiting("AgentMutation");

app.MapPost("/api/v1/devices/{deviceId:guid}/session-cleanup/override", async (
    Guid deviceId,
    OverrideCyberSessionCleanupRequest request,
    ClaimsPrincipal user,
    CyberDbContext database,
    TimeProvider timeProvider,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();

    var reason = request.Reason?.Trim() ?? string.Empty;
    if (reason.Length is < 10 or > 500 || !request.ProfileDeletionVerified)
        return Results.BadRequest(new
        {
            error = "manual-profile-deletion-verification-required",
            message = "A reason and confirmation that the temporary profile was manually deleted are required."
        });

    await using var transaction = await database.Database.BeginTransactionAsync(
        System.Data.IsolationLevel.Serializable, cancellationToken);
    var device = await database.Devices.SingleOrDefaultAsync(
        x => x.Id == deviceId && x.IsEnabled, cancellationToken);
    if (device is null)
        return Results.NotFound(new { error = "device-not-found" });

    if (!device.SessionCleanupPending || device.SessionCleanupStalledAtUtc is null)
        return Results.Conflict(new { error = "session-cleanup-not-stalled" });

    var hasActiveSession = await database.Sessions.AnyAsync(
        x => x.DeviceId == deviceId &&
             (x.Status == CyberSessionStatus.Running || x.Status == CyberSessionStatus.Paused),
        cancellationToken);
    if (hasActiveSession)
        return Results.Conflict(new { error = "device-has-active-session" });

    var actor = await database.Users.SingleOrDefaultAsync(
        x => x.Id == actorId && x.IsEnabled, cancellationToken);
    if (actor is null)
        return Results.Unauthorized();

    var previousError = device.SessionCleanupLastError;
    var now = timeProvider.GetUtcNow();
    device.SessionCleanupPending = false;
    device.SessionCleanupPendingSinceUtc = null;
    device.SessionCleanupStalledAtUtc = null;
    device.SessionCleanupOverrideAtUtc = now;
    device.SessionCleanupOverrideReason = reason;
    device.SessionCleanupLastError = null;

    database.AuditEntries.Add(new CyberAuditEntry
    {
        ActorUserId = actor.Id,
        ActorDisplayNameSnapshot = actor.DisplayName,
        Action = "device.session-cleanup-override",
        TargetType = "device",
        TargetId = device.Id.ToString("D"),
        DetailsJson = System.Text.Json.JsonSerializer.Serialize(new
        {
            reason,
            profileDeletionVerified = true,
            previousError
        }),
        OccurredAtUtc = now,
        OccurredAtUtcUnixMilliseconds = now.ToUnixTimeMilliseconds()
    });

    await database.SaveChangesAsync(cancellationToken);
    await transaction.CommitAsync(cancellationToken);
    return Results.Ok(new { deviceId = device.Id, sessionCleanupPending = device.SessionCleanupPending, overrideAtUtc = device.SessionCleanupOverrideAtUtc });
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/agent/session-state", async (
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberSessionService sessions,
    CyberDbContext database,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var snapshot = await sessions.GetAgentSessionSnapshotAsync(deviceId.Value, cancellationToken);
    return Results.Ok(snapshot);
}).RequireRateLimiting("AgentPolling");

app.MapGet("/api/v1/agent/games", async (
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberGameService games,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    return Results.Ok(await games.GetAvailableGamesForDeviceAsync(deviceId.Value, cancellationToken));
}).RequireRateLimiting("AgentPolling");

app.MapPost("/api/v1/agent/games/{gameId:guid}/launch", async (
    Guid gameId,
    HttpContext context,
    CyberDevicePairingService pairing,
    CyberGameService games,
    CancellationToken cancellationToken) =>
{
    var deviceId = await pairing.GetAuthenticatedDeviceIdAsync(
        ReadBearerCredential(context), cancellationToken);
    if (deviceId is null)
        return Results.Unauthorized();

    var grant = await games.AuthorizeLaunchAsync(deviceId.Value, gameId, cancellationToken);
    return grant is null
        ? Results.Conflict(new { error = "session-or-game-not-authorized" })
        : Results.Ok(grant);
}).RequireRateLimiting("AgentMutation");

app.MapGet("/api/v1/settings/pricing", async (
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
{
    try
    {
        return Results.Ok(await sessions.GetPricingAsync(cancellationToken));
    }
    catch (InvalidOperationException exception)
    {
        return Results.Problem(title: exception.Message, statusCode: StatusCodes.Status503ServiceUnavailable);
    }
}).RequireAuthorization("ShopStaff");

app.MapPut("/api/v1/settings/pricing", async (
    UpdateCyberPricingRequest request,
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
{
    try
    {
        var result = await sessions.UpdatePricingAsync(
            request.HourlyRateMinor,
            request.MinimumChargeMinor,
            request.RoundingBucketMilliseconds,
            request.RoundingMode,
            cancellationToken);
        return Results.Ok(result);
    }
    catch (SessionServiceException exception)
    {
        return MapSessionError(exception);
    }
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/customers", async (
    CyberDbContext database,
    CancellationToken cancellationToken) =>
{
    var customers = await database.Customers.AsNoTracking()
        .Select(x => new CyberCustomerSummaryResponse(
            x.Id, x.Name, x.PhoneNumber, x.Sessions.Count,
            x.CreatedAtUtc, x.LastSeenAtUtc))
        .ToListAsync(cancellationToken);
    return Results.Ok(customers.OrderByDescending(x => x.LastSeenAtUtc).ToList());
}).RequireAuthorization("ShopStaff");

app.MapGet("/api/v1/customers/{customerId:guid}", async (
    Guid customerId,
    CyberDbContext database,
    CancellationToken cancellationToken) =>
{
    var customer = await database.Customers.AsNoTracking()
        .SingleOrDefaultAsync(x => x.Id == customerId, cancellationToken);
    if (customer is null)
        return Results.NotFound(new { error = "customer-not-found" });

    var sessions = await database.Sessions.AsNoTracking()
        .Where(x => x.CustomerId == customerId)
        .Select(x => new CyberCustomerSessionHistoryResponse(
            x.Id,
            database.Devices.Where(d => d.Id == x.DeviceId).Select(d => d.DisplayName).FirstOrDefault() ?? "Unknown device",
            x.Status.ToString(), x.StartedAtUtc, x.EndedAtUtc,
            x.AccumulatedActiveMilliseconds, x.FinalPlayChargeMinor,
            database.Payments.Where(p => p.SessionId == x.Id).Select(p => p.InvoiceNumber).FirstOrDefault(),
            database.Payments.Where(p => p.SessionId == x.Id).Select(p => p.PaymentMethod).FirstOrDefault(),
            database.Payments.Where(p => p.SessionId == x.Id).Select(p => (long?)p.ReceivedMinor).FirstOrDefault(),
            database.Payments.Where(p => p.SessionId == x.Id).Select(p => (long?)p.ChangeMinor).FirstOrDefault(),
            database.Payments.Where(p => p.SessionId == x.Id).Select(p => (DateTimeOffset?)p.PaidAtUtc).FirstOrDefault()))
        .ToListAsync(cancellationToken);
    sessions = sessions.OrderByDescending(x => x.StartedAtUtc).ToList();

    return Results.Ok(new CyberCustomerHistoryResponse(
        customer.Id, customer.Name, customer.PhoneNumber,
        customer.CreatedAtUtc, customer.LastSeenAtUtc, sessions));
}).RequireAuthorization("ShopStaff");

app.MapGet("/api/v1/sessions/open", async (
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
    Results.Ok(await sessions.GetOpenSessionsAsync(cancellationToken)))
    .RequireAuthorization("ShopStaff");

app.MapGet("/api/v1/sessions/{sessionId:guid}", async (
    Guid sessionId,
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
{
    var session = await sessions.GetSessionAsync(sessionId, cancellationToken);
    return session is null ? Results.NotFound() : Results.Ok(session);
}).RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/sessions/start", async (
    StartCyberSessionRequest request,
    ClaimsPrincipal user,
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();

    try
    {
        var result = await sessions.StartAsync(
            request.DeviceId, request.CustomerName, request.CustomerPhoneNumber, request.PlannedDurationMilliseconds,
            request.IdempotencyKey, actorId, cancellationToken);
        return Results.Ok(result);
    }
    catch (SessionServiceException exception)
    {
        return MapSessionError(exception);
    }
}).RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/sessions/{sessionId:guid}/extend", async (
    Guid sessionId,
    ExtendCyberSessionRequest request,
    ClaimsPrincipal user,
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        var additionalMilliseconds = checked((long)request.AdditionalMinutes * 60_000L);
        return Results.Ok(await sessions.ExtendAsync(
            sessionId, additionalMilliseconds, request.IdempotencyKey, actorId, cancellationToken));
    }
    catch (SessionServiceException exception)
    {
        return MapSessionError(exception);
    }
    catch (OverflowException)
    {
        return Results.BadRequest(new { error = "Additional duration is out of range." });
    }
}).RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/sessions/{sessionId:guid}/pause", async (
    Guid sessionId,
    CyberSessionActionRequest request,
    ClaimsPrincipal user,
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await sessions.PauseAsync(sessionId, request.IdempotencyKey, actorId, cancellationToken));
    }
    catch (SessionServiceException exception)
    {
        return MapSessionError(exception);
    }
}).RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/sessions/{sessionId:guid}/resume", async (
    Guid sessionId,
    CyberSessionActionRequest request,
    ClaimsPrincipal user,
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await sessions.ResumeAsync(sessionId, request.IdempotencyKey, actorId, cancellationToken));
    }
    catch (SessionServiceException exception)
    {
        return MapSessionError(exception);
    }
}).RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/sessions/{sessionId:guid}/end", async (
    Guid sessionId,
    CyberSessionActionRequest request,
    ClaimsPrincipal user,
    CyberSessionService sessions,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await sessions.EndAsync(sessionId, request.IdempotencyKey, actorId, cancellationToken));
    }
    catch (SessionServiceException exception)
    {
        return MapSessionError(exception);
    }
}).RequireAuthorization("ShopStaff");

app.MapGet("/api/v1/sessions/completed", async (
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
    Results.Ok(await checkout.GetCompletedSessionsAsync(cancellationToken)))
    .RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/sessions/{sessionId:guid}/checkout", async (
    Guid sessionId,
    CheckoutCyberSessionRequest request,
    ClaimsPrincipal user,
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();

    try
    {
        var invoice = await checkout.CheckoutAsync(
            sessionId, request.PaymentMethod, request.ReceivedMinor,
            request.IdempotencyKey, actorId, cancellationToken);
        return Results.Ok(invoice);
    }
    catch (CheckoutServiceException exception)
    {
        return MapCheckoutError(exception);
    }
}).RequireAuthorization("ShopStaff");

app.MapGet("/api/v1/invoices/{invoiceNumber}", async (
    string invoiceNumber,
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
{
    var invoice = await checkout.GetInvoiceAsync(invoiceNumber, cancellationToken);
    return invoice is null ? Results.NotFound(new { error = "invoice-not-found" }) : Results.Ok(invoice);
}).RequireAuthorization("ShopStaff");

app.MapGet("/api/v1/invoices", async (
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
    Results.Ok(await checkout.GetInvoicesAsync(cancellationToken)))
    .RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/invoices/{invoiceNumber}/refund", async (
    string invoiceNumber,
    AdjustCyberInvoiceRequest request,
    ClaimsPrincipal user,
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await checkout.RefundInvoiceAsync(
            invoiceNumber, request.Reason, actorId, cancellationToken));
    }
    catch (CheckoutServiceException exception)
    {
        return MapCheckoutError(exception);
    }
}).RequireAuthorization("ShopManagers");

app.MapPost("/api/v1/invoices/{invoiceNumber}/cancel", async (
    string invoiceNumber,
    AdjustCyberInvoiceRequest request,
    ClaimsPrincipal user,
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await checkout.CancelInvoiceAsync(
            invoiceNumber, request.Reason, actorId, cancellationToken));
    }
    catch (CheckoutServiceException exception)
    {
        return MapCheckoutError(exception);
    }
}).RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/shifts/current", async (
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
    Results.Ok(await checkout.GetCurrentShiftAsync(cancellationToken)))
    .RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/shifts/open", async (
    OpenCyberShiftRequest request,
    ClaimsPrincipal user,
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await checkout.OpenShiftAsync(request.OpeningFloatMinor, actorId, cancellationToken));
    }
    catch (CheckoutServiceException exception)
    {
        return MapCheckoutError(exception);
    }
}).RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/shifts/close", async (
    CloseCyberShiftRequest request,
    ClaimsPrincipal user,
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await checkout.CloseShiftAsync(request.CountedCashMinor, actorId, cancellationToken));
    }
    catch (CheckoutServiceException exception)
    {
        return MapCheckoutError(exception);
    }
}).RequireAuthorization("ShopStaff");

app.MapPost("/api/v1/expenses", async (
    CreateCyberExpenseRequest request,
    ClaimsPrincipal user,
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
{
    if (!TryGetActorId(user, out var actorId))
        return Results.Unauthorized();
    try
    {
        return Results.Ok(await checkout.AddExpenseAsync(
            request.Description, request.PaymentMethod, request.AmountMinor, actorId, cancellationToken));
    }
    catch (CheckoutServiceException exception)
    {
        return MapCheckoutError(exception);
    }
}).RequireAuthorization("ShopStaff");

app.MapGet("/api/v1/reports/day", async (
    DateOnly date,
    CyberCheckoutService checkout,
    CancellationToken cancellationToken) =>
    Results.Ok(await checkout.GetDailyReportAsync(date, cancellationToken)))
    .RequireAuthorization("ShopManagers");

app.MapGet("/api/v1/reports/period", async (
    DateOnly fromDate,
    DateOnly toDate,
    CyberReportingService reports,
    CancellationToken cancellationToken) =>
{
    try
    {
        return Results.Ok(await reports.GetPeriodReportAsync(fromDate, toDate, cancellationToken));
    }
    catch (ArgumentOutOfRangeException exception)
    {
        return Results.BadRequest(new { error = exception.Message });
    }
}).RequireAuthorization("ShopManagers");

try
{
    await app.StartAsync();
    startupComplete = true;
    await app.WaitForShutdownAsync();
}
catch (Exception exception)
{
    WriteStartupDiagnostic("Server startup or run failure", exception);
    throw;
}

static bool TryGetActorId(ClaimsPrincipal user, out Guid id) =>
    Guid.TryParse(user.FindFirstValue(ClaimTypes.NameIdentifier), out id);

static string GetDeviceCredentialPartitionKey(HttpContext context)
{
    const string bearerPrefix = "Bearer ";
    var authorization = context.Request.Headers["Authorization"].ToString();
    var credential = authorization.StartsWith(bearerPrefix, StringComparison.OrdinalIgnoreCase)
        ? authorization[bearerPrefix.Length..].Trim()
        : string.Empty;

    if (credential.Length == 0)
        return $"ip:{context.Connection.RemoteIpAddress?.ToString() ?? "unknown"}";

    var fingerprint = SHA256.HashData(Encoding.UTF8.GetBytes(credential));
    return Convert.ToHexString(fingerprint);
}

static string? ReadBearerCredential(HttpContext context)
{
    var authorization = context.Request.Headers["Authorization"].ToString();
    return authorization.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase)
        ? authorization["Bearer ".Length..].Trim()
        : null;
}

static IResult MapCyberCommandError(CyberCommandException exception) =>
    exception.Error switch
    {
        CyberCommandError.NotFound => Results.NotFound(new { error = exception.Message }),
        CyberCommandError.DeviceUnavailable or CyberCommandError.DeviceBusy or CyberCommandError.InvalidState =>
            Results.Conflict(new { error = exception.Message }),
        _ => Results.BadRequest(new { error = exception.Message })
    };

static IResult MapUserAdministrationError(UserAdministrationException exception) =>
    exception.Error switch
    {
        UserAdministrationError.UserNotFound => Results.NotFound(new { error = exception.Message }),
        UserAdministrationError.UserNameAlreadyExists or UserAdministrationError.LastEnabledOwner or
        UserAdministrationError.SelfRoleChangeNotAllowed => Results.Conflict(new { error = exception.Message }),
        UserAdministrationError.Forbidden => Results.Forbid(),
        _ => Results.BadRequest(new { error = exception.Message })
    };

static IResult MapCheckoutError(CheckoutServiceException exception) =>
    exception.Error switch
    {
        CheckoutServiceError.SessionNotFound or CheckoutServiceError.InvoiceNotFound =>
            Results.NotFound(new { error = exception.Message }),
        CheckoutServiceError.AlreadyPaid or CheckoutServiceError.ShiftAlreadyOpen or
        CheckoutServiceError.ShiftNotOpen or CheckoutServiceError.SessionNotCompleted =>
            Results.Conflict(new { error = exception.Message }),
        _ => Results.BadRequest(new { error = exception.Message })
    };

static IResult MapSessionError(SessionServiceException exception) =>
    exception.Error switch
    {
        SessionServiceError.NotFound => Results.NotFound(new { error = exception.Message }),
        SessionServiceError.DeviceUnavailable or SessionServiceError.AlreadyActive or SessionServiceError.InvalidState =>
            Results.Conflict(new { error = exception.Message }),
        SessionServiceError.PricingNotConfigured => Results.Problem(
            title: exception.Message,
            statusCode: StatusCodes.Status503ServiceUnavailable),
        _ => Results.BadRequest(new { error = exception.Message })
    };

static bool IsLoopback(IPAddress? address)
{
    if (address is null)
        return false;

    var normalized = address.IsIPv4MappedToIPv6 ? address.MapToIPv4() : address;
    return IPAddress.IsLoopback(normalized);
}

static X509Certificate2 LoadLanServerCertificate(string thumbprint)
{
    var normalizedThumbprint = new string(thumbprint.Where(Uri.IsHexDigit).ToArray());
    if (normalizedThumbprint.Length is not (40 or 64))
        throw new InvalidOperationException(
            "LAN mode requires a SHA-1 or SHA-256 certificate thumbprint from the LocalMachine\\My store.");

    using var store = new X509Store(StoreName.My, StoreLocation.LocalMachine);
    store.Open(OpenFlags.ReadOnly);

    var matches = store.Certificates.Find(
        X509FindType.FindByThumbprint,
        normalizedThumbprint,
        validOnly: false);

    var certificate = matches
        .OfType<X509Certificate2>()
        .FirstOrDefault(candidate => candidate.HasPrivateKey);

    if (certificate is null)
        throw new InvalidOperationException(
            $"The configured LAN TLS certificate '{normalizedThumbprint}' was not found with a private key in LocalMachine\\My.");

    var nowUtc = DateTime.UtcNow;
    if (certificate.NotBefore.ToUniversalTime() > nowUtc ||
        certificate.NotAfter.ToUniversalTime() <= nowUtc)
    {
        throw new InvalidOperationException("The configured LAN TLS certificate is not currently valid.");
    }

    var serverAuthenticationOid = "1.3.6.1.5.5.7.3.1";
    var enhancedKeyUsage = certificate.Extensions
        .OfType<X509EnhancedKeyUsageExtension>()
        .FirstOrDefault();

    if (enhancedKeyUsage is null ||
        !enhancedKeyUsage.EnhancedKeyUsages.Cast<Oid>()
            .Any(oid => string.Equals(oid.Value, serverAuthenticationOid, StringComparison.Ordinal)))
    {
        throw new InvalidOperationException(
            "The configured LAN TLS certificate must include the Server Authentication EKU.");
    }

    using var privateKey = certificate.GetRSAPrivateKey();
    if (privateKey is null)
        throw new InvalidOperationException("The LAN TLS certificate private key is not accessible to the server service account.");

    return new X509Certificate2(certificate);
}


public sealed record SetDeviceMaintenanceResponse(Guid DeviceId, bool Enabled, string Status);

public partial class Program
{
}
