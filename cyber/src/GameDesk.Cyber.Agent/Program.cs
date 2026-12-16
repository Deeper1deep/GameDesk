using GameDesk.Cyber.Agent;
using GameDesk.Cyber.Agent.Services;

var builder = Host.CreateApplicationBuilder(args);

builder.Services.AddWindowsService(options =>
{
    options.ServiceName = "GameDesk Cyber PC Agent";
});

builder.Services.Configure<AgentOptions>(
    builder.Configuration.GetSection(AgentOptions.SectionName));

builder.Services.AddHttpClient<AgentApiClient>();
builder.Services.AddSingleton<AgentIdentityStore>();
builder.Services.AddSingleton<LauncherStateStore>();
builder.Services.AddHostedService<AgentWorker>();
builder.Services.AddHostedService<LauncherPipeServer>();

await builder.Build().RunAsync();