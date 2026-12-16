using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;

var builder = WebApplication.CreateBuilder(args);

var dataRoot = OperatingSystem.IsWindows()
    ? Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData)
    : Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);

if (string.IsNullOrWhiteSpace(dataRoot))
{
    dataRoot = AppContext.BaseDirectory;
}

var cyberDataDirectory = Path.Combine(dataRoot, "GameDesk", "Cyber");
Directory.CreateDirectory(cyberDataDirectory);

var defaultDatabasePath = Path.Combine(cyberDataDirectory, "gamedesk-cyber.db");
var configuredConnectionString = builder.Configuration.GetConnectionString("CyberDatabase");
var connectionString = !string.IsNullOrWhiteSpace(configuredConnectionString)
    ? configuredConnectionString
    : $"Data Source={defaultDatabasePath};Foreign Keys=True;Pooling=True";

builder.Services.AddProblemDetails();
builder.Services.AddDbContext<CyberDbContext>(options => options.UseSqlite(connectionString));

var app = builder.Build();

await using (var startupScope = app.Services.CreateAsyncScope())
{
    var database = startupScope.ServiceProvider.GetRequiredService<CyberDbContext>();
    await database.Database.MigrateAsync();
}

app.UseExceptionHandler();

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

app.Run();

public partial class Program
{
}