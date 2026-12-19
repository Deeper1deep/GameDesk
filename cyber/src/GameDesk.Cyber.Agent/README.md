# GameDesk Cyber PC Agent

This is the background service installed on a Windows customer PC. It is intentionally separate from the interactive GameDesk Launcher.

## Current scope

- Windows Service hosting.
- First-run enrollment using a short-lived one-time pairing code.
- Per-install stable device ID.
- Device credential protected with Windows DPAPI CurrentUser under the Windows service account profile.
- Periodic authenticated heartbeat.
- System-drive free-space telemetry when available.
- Reconnection after transient network failures.

CPU and physical RAM telemetry are not reported yet; they require a validated Windows-specific collector. The Agent does not execute remote commands yet. It does not lock, unlock, shut down, or launch applications at this stage.

## Configuration

Configure the `GameDeskCyber` section for the service:

- `ServerUrl`: the Cyber Server URL.
- `PairingCode`: a six-digit, one-use code generated in Windows Manager. It expires after five minutes.
- `DisplayName`: optional display name; defaults to the Windows machine name.
- `AgentVersion` and `LauncherVersion`: reporting versions.
- `HeartbeatSeconds`: 5–120 seconds; defaults to 15.

Never commit a real pairing code, device token, server password, or certificate private key. The pairing code is an enrollment secret; remove it from the local configuration after successful enrollment. The long-lived device token is never written to appsettings or logs; it is stored under the service account profile using DPAPI CurrentUser.

The service should run under a dedicated Windows service identity with a protected profile and least privileges. Do not run it as an interactive user to make the Launcher work; the Launcher is a separate interactive process.

LAN connections require HTTPS. Until the dedicated server has TLS provisioned, remote HTTP is rejected by the server and the Agent cannot pair over a LAN using clear-text HTTP.
