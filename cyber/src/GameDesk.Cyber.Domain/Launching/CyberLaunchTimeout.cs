namespace GameDesk.Cyber.Domain.Launching;

/// <summary>
/// Shared upper bound for a local game launch request across the Agent and Launcher.
/// </summary>
public static class CyberLaunchTimeout
{
    public static readonly TimeSpan Default = TimeSpan.FromSeconds(45);
}
