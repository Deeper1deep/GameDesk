using System.IO.Pipes;
using System.IO.Pipes.AccessControl;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;

namespace GameDesk.Cyber.Agent.Services;

public sealed record LauncherPipeRequest(string Type);

public sealed class LauncherPipeServer(
    LauncherStateStore stateStore,
    ILogger<LauncherPipeServer> logger) : BackgroundService
{
    private const string PipeName = "GameDeskCyberLauncher";
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        if (!OperatingSystem.IsWindows())
        {
            logger.LogWarning("The local Launcher named pipe is available only on Windows.");
            return;
        }

        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                using var pipe = CreateServerPipe();
                await pipe.WaitForConnectionAsync(stoppingToken);
                await HandleClientAsync(pipe, stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                logger.LogWarning(exception, "GameDesk Launcher local pipe request failed.");
                try
                {
                    await Task.Delay(TimeSpan.FromMilliseconds(500), stoppingToken);
                }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
                {
                    break;
                }
            }
        }
    }

    private static NamedPipeServerStream CreateServerPipe()
    {
        var security = new PipeSecurity();
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null),
            PipeAccessRights.FullControl,
            AccessControlType.Allow));
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.InteractiveSid, null),
            PipeAccessRights.ReadWrite,
            AccessControlType.Allow));
        security.AddAccessRule(new PipeAccessRule(
            new SecurityIdentifier(WellKnownSidType.NetworkSid, null),
            PipeAccessRights.FullControl,
            AccessControlType.Deny));

        return NamedPipeServerStreamAcl.Create(
            PipeName,
            PipeDirection.InOut,
            maxNumberOfServerInstances: 1,
            PipeTransmissionMode.Byte,
            PipeOptions.Asynchronous | PipeOptions.FirstPipeInstance,
            inBufferSize: 4096,
            outBufferSize: 4096,
            pipeSecurity: security);
    }

    private async Task HandleClientAsync(
        NamedPipeServerStream pipe,
        CancellationToken cancellationToken)
    {
        using var reader = new StreamReader(
            pipe, Encoding.UTF8, detectEncodingFromByteOrderMarks: false, 4096, leaveOpen: true);
        using var writer = new StreamWriter(
            pipe, new UTF8Encoding(encoderShouldEmitUTF8Identifier: false), 4096, leaveOpen: true)
        {
            AutoFlush = true
        };

        using var requestTimeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        requestTimeout.CancelAfter(TimeSpan.FromSeconds(5));
        var line = await reader.ReadLineAsync(requestTimeout.Token);
        if (string.IsNullOrWhiteSpace(line) || line.Length > 4096)
        {
            await writer.WriteLineAsync("{\"error\":\"invalid-request\"}");
            return;
        }

        LauncherPipeRequest? request;
        try
        {
            request = JsonSerializer.Deserialize<LauncherPipeRequest>(line, JsonOptions);
        }
        catch (JsonException)
        {
            await writer.WriteLineAsync("{\"error\":\"invalid-json\"}");
            return;
        }

        if (!string.Equals(request?.Type, "GetState", StringComparison.Ordinal))
        {
            await writer.WriteLineAsync("{\"error\":\"unsupported-operation\"}");
            return;
        }

        var snapshot = stateStore.GetSnapshot();
        var response = JsonSerializer.Serialize(snapshot, JsonOptions);
        await writer.WriteLineAsync(response);
    }
}