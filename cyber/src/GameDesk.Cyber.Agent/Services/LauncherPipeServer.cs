using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;

namespace GameDesk.Cyber.Agent.Services;

public sealed record LauncherPipeRequest(string Type, Guid? GameId = null);
public sealed record LauncherPipeError(string ErrorCode, string Message);
public sealed record LauncherPipeOperationResult(bool Succeeded, string Message);

public sealed class LauncherPipeServer(
    LauncherStateStore stateStore,
    AgentApiClient api,
    AgentIdentityStore identityStore,
    DisposableCustomerSessionRunner customerSessionRunner,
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
        requestTimeout.CancelAfter(TimeSpan.FromSeconds(45));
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

        if (string.Equals(request?.Type, "GetState", StringComparison.Ordinal))
        {
            var snapshot = stateStore.GetSnapshot(customerSessionRunner.IsGameRunning);
            await writer.WriteLineAsync(JsonSerializer.Serialize(snapshot, JsonOptions));
            return;
        }

        if (string.Equals(request?.Type, "StopGame", StringComparison.Ordinal))
        {
            try
            {
                await customerSessionRunner.StopGameAsync(requestTimeout.Token);
                await writer.WriteLineAsync(JsonSerializer.Serialize(
                    new LauncherPipeOperationResult(true, "The customer game was stopped."),
                    JsonOptions));
            }
            catch (Exception exception) when (exception is not OperationCanceledException)
            {
                logger.LogWarning(exception, "The Agent could not stop the customer game on Launcher request.");
                await writer.WriteLineAsync(JsonSerializer.Serialize(
                    new LauncherPipeError("stop-denied", "The Agent could not safely stop the customer game."),
                    JsonOptions));
            }
            return;
        }

        if (!string.Equals(request?.Type, "LaunchGame", StringComparison.Ordinal) ||
            request.GameId is null || request.GameId == Guid.Empty)
        {
            await writer.WriteLineAsync(JsonSerializer.Serialize(
                new LauncherPipeError("unsupported-operation", "The requested local operation is not supported."),
                JsonOptions));
            return;
        }

        try
        {
            if (customerSessionRunner.HasPendingCustomerProfileRecovery)
            {
                await writer.WriteLineAsync(JsonSerializer.Serialize(
                    new LauncherPipeError("customer-profile-cleanup-pending", "This PC is locked until its previous customer's temporary Windows profile has been safely removed."),
                    JsonOptions));
                return;
            }
        }
        catch (Exception exception)
        {
            logger.LogError(exception, "The customer profile journal could not be verified; game launch is blocked.");
            await writer.WriteLineAsync(JsonSerializer.Serialize(
                new LauncherPipeError("customer-profile-journal-unavailable", "The Agent could not verify customer-profile cleanup, so game launch is blocked."),
                JsonOptions));
            return;
        }

        var currentState = stateStore.GetSnapshot(customerSessionRunner.IsGameRunning);
        if (!currentState.ServerConnected || !currentState.CanLaunchGames ||
            currentState.SessionId is null ||
            !currentState.AvailableGames.Any(x => x.GameId == request.GameId.Value))
        {
            await writer.WriteLineAsync(JsonSerializer.Serialize(
                new LauncherPipeError("session-not-authorized", "An active session and an assigned game are required."),
                JsonOptions));
            return;
        }

        try
        {
            var identity = identityStore.Load();
            if (identity is null)
                throw new InvalidOperationException("The PC Agent has not been paired.");

            var clientSessionId = GetClientInteractiveSessionId(pipe);
            var grant = await api.RequestGameLaunchAsync(identity, request.GameId.Value, requestTimeout.Token);
            if (grant.SessionId != currentState.SessionId.Value || grant.GameId != request.GameId.Value)
                throw new InvalidOperationException("The server returned a launch grant for a different customer session or game.");

            await customerSessionRunner.StartGameAsync(grant, identity.DeviceId, clientSessionId, requestTimeout.Token);
            await writer.WriteLineAsync(JsonSerializer.Serialize(
                new LauncherPipeOperationResult(true, "The game started in the disposable customer account."),
                JsonOptions));
        }
        catch (Exception exception) when (exception is not OperationCanceledException)
        {
            logger.LogWarning(exception, "GameDesk denied or could not execute a local game launch request.");
            await writer.WriteLineAsync(JsonSerializer.Serialize(
                new LauncherPipeError("launch-denied", "The Agent could not safely launch the game in a disposable customer account."),
                JsonOptions));
        }
    }

    private static uint GetClientInteractiveSessionId(NamedPipeServerStream pipe)
    {
        if (!GetNamedPipeClientProcessId(pipe.SafePipeHandle.DangerousGetHandle(), out var processId) ||
            !ProcessIdToSessionId(processId, out var sessionId) ||
            sessionId == 0 || sessionId == uint.MaxValue)
            throw new InvalidOperationException("The Launcher must run in an interactive Windows desktop session.");

        return sessionId;
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetNamedPipeClientProcessId(IntPtr pipe, out uint clientProcessId);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool ProcessIdToSessionId(uint processId, out uint sessionId);
}