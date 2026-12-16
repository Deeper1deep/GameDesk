using System.IO.Pipes;
using System.Text;
using System.Text.Json;

namespace GameDesk.Cyber.Launcher.Services;

public sealed record LauncherStateSnapshot(
    bool ServerConnected,
    bool SessionActive,
    bool CanLaunchGames,
    string StatusMessage,
    long? RemainingMilliseconds,
    DateTimeOffset UpdatedAtUtc);

public sealed class LauncherPipeClient
{
    private const string PipeName = "GameDeskCyberLauncher";
    private static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web);

    public async Task<LauncherStateSnapshot> GetStateAsync(CancellationToken cancellationToken)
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

        var request = JsonSerializer.Serialize(new { type = "GetState" }, JsonOptions);
        await writer.WriteLineAsync(request);

        var response = await reader.ReadLineAsync(cancellationToken);
        if (string.IsNullOrWhiteSpace(response))
            throw new IOException("The local Agent returned an empty response.");

        var state = JsonSerializer.Deserialize<LauncherStateSnapshot>(response, JsonOptions);
        if (state is null || string.IsNullOrWhiteSpace(state.StatusMessage))
            throw new InvalidDataException("The local Agent returned an invalid session state.");

        return state;
    }
}