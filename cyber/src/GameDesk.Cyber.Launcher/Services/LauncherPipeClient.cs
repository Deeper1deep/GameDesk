using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Text;
using System.Text.Json;

namespace GameDesk.Cyber.Launcher.Services;

public sealed record LauncherGameOption(
    Guid GameId,
    string Name,
    string Description,
    string Category);

public sealed record LauncherStateSnapshot(
    bool ServerConnected,
    bool SessionActive,
    bool CanLaunchGames,
    string StatusMessage,
    long? RemainingMilliseconds,
    DateTimeOffset UpdatedAtUtc,
    IReadOnlyList<LauncherGameOption> AvailableGames,
    string? SessionDataDirectory = null,
    Guid? SessionId = null,
    bool GameRunning = false);

public sealed record LauncherGameLaunchGrant(
    Guid GameId,
    Guid SessionId,
    string GameName,
    string ExecutablePath,
    string WorkingDirectory,
    string Arguments);

public sealed record LauncherPipeError(string ErrorCode, string Message);
public sealed record LauncherPipeOperationResult(bool Succeeded, string Message);

public sealed class LauncherPipeClient
{
    private const string PipeName = "GameDeskCyberLauncher";
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    public async Task<LauncherStateSnapshot> GetStateAsync(CancellationToken cancellationToken)
    {
        var response = await SendRequestAsync(new { type = "GetState" }, cancellationToken);
        var state = JsonSerializer.Deserialize<LauncherStateSnapshot>(response, JsonOptions);
        if (state is null || string.IsNullOrWhiteSpace(state.StatusMessage))
            throw new InvalidDataException("The local Agent returned an invalid session state.");
        return state;
    }

    public async Task RequestGameLaunchAsync(
        Guid gameId,
        CancellationToken cancellationToken)
    {
        var response = await SendRequestAsync(
            new { type = "LaunchGame", gameId },
            cancellationToken);
        EnsureOperationSucceeded(response, "The local Agent could not launch the game.");
    }

    public async Task StopGameAsync(CancellationToken cancellationToken)
    {
        var response = await SendRequestAsync(
            new { type = "StopGame" },
            cancellationToken);
        EnsureOperationSucceeded(response, "The local Agent could not stop the game.");
    }

    private static void EnsureOperationSucceeded(string response, string fallbackMessage)
    {
        var error = JsonSerializer.Deserialize<LauncherPipeError>(response, JsonOptions);
        if (error is not null && !string.IsNullOrWhiteSpace(error.ErrorCode))
            throw new InvalidOperationException(error.Message);

        var result = JsonSerializer.Deserialize<LauncherPipeOperationResult>(response, JsonOptions);
        if (result is null || !result.Succeeded)
            throw new InvalidDataException(
                string.IsNullOrWhiteSpace(result?.Message) ? fallbackMessage : result.Message);
    }

    private async Task<string> SendRequestAsync(
        object request,
        CancellationToken cancellationToken)
    {
        await using var pipe = new NamedPipeClientStream(
            ".",
            PipeName,
            PipeDirection.InOut,
            PipeOptions.Asynchronous);

        await pipe.ConnectAsync(1500, cancellationToken);

        using var writer = new StreamWriter(
            pipe, new UTF8Encoding(encoderShouldEmitUTF8Identifier: false), 4096, leaveOpen: true)
        {
            AutoFlush = true
        };
        using var reader = new StreamReader(
            pipe, Encoding.UTF8, detectEncodingFromByteOrderMarks: false, 4096, leaveOpen: true);

        await writer.WriteLineAsync(JsonSerializer.Serialize(request, JsonOptions));
        return await reader.ReadLineAsync(cancellationToken)
            ?? throw new IOException("The local Agent returned an empty response.");
    }

}