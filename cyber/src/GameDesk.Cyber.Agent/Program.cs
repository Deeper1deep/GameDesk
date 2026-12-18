using GameDesk.Cyber.Agent;
using GameDesk.Cyber.Agent.Services;

var builder = Host.CreateApplicationBuilder(args);

builder.Services.AddWindowsService(options =>
{
    options.ServiceName = "GameDeskCyberAgent";
});

builder.Services.Configure<AgentOptions>(
    builder.Configuration.GetSection(AgentOptions.SectionName));

builder.Services.AddHttpClient();
builder.Services.AddSingleton<AgentApiClient>(services =>
{
    var factory = services.GetRequiredService<IHttpClientFactory>();
    return new AgentApiClient(factory.CreateClient());
});
builder.Services.AddSingleton<AgentIdentityStore>();
builder.Services.AddSingleton<LauncherStateStore>();
builder.Services.AddSingleton<SessionWorkspaceCleaner>();
builder.Services.AddSingleton<CustomerProfileJournal>();
builder.Services.AddSingleton<DisposableCustomerSessionRunner>();
builder.Services.AddSingleton<GameDeploymentInstaller>();
builder.Services.AddHostedService<AgentWorker>();
builder.Services.AddHostedService<GameDeploymentWorker>();
builder.Services.AddHostedService<LauncherPipeServer>();

await builder.Build().RunAsync();