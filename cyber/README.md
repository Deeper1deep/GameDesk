# GameDesk Cyber

GameDesk Cyber is the Windows/LAN expansion of GameDesk. It is developed separately from the existing Android application.

## Confirmed product decisions

- A dedicated Windows PC hosts the local server.
- Windows Manager is the cashier/admin workstation application.
- Each customer PC runs a background Agent and a separate full-screen Launcher.
- Android remains usable in standalone mode and can optionally connect to the local server.
- The first production capacity target is 50 Windows client PCs.
- Core shop operations must work without internet access.
- No production release, Android update, installer publication, or update-manifest change is permitted without the owner's explicit approval.

## Technology decision

The Windows and server components use C# on .NET 10 LTS. This is the most practical fit for Windows Services, WPF desktop applications, Windows APIs, and a single maintainable Windows toolchain. Rust remains technically viable but is not justified for the initial 50-client target; it may be considered later for a measured, isolated performance-sensitive component. The existing Android application remains Kotlin/Jetpack Compose.

See [the language ADR](docs/adr/0001-language-and-platform.md).

## Workspace

- `src/GameDesk.Cyber.Server`: dedicated local server foundation.
- `src/GameDesk.Cyber.Domain`: pure business rules shared by Cyber components.
- `tests/GameDesk.Cyber.Domain.Tests`: billing parity tests based on Android test vectors.
- `docs/architecture.md`: system boundaries and architectural decisions.
- `docs/phase-0-audit.md`: findings from the existing Android repository.

## Development

Prerequisite: .NET 10 SDK.

From this directory:

    dotnet restore src/GameDesk.Cyber.Server/GameDesk.Cyber.Server.csproj
    dotnet build src/GameDesk.Cyber.Server/GameDesk.Cyber.Server.csproj --no-restore
    dotnet test tests/GameDesk.Cyber.Domain.Tests/GameDesk.Cyber.Domain.Tests.csproj

The server binds to loopback by default. It rejects non-loopback HTTP until TLS is configured. For first-run owner setup, set `GameDesk__Cyber__BootstrapSecret` in the dedicated server process environment to a random value of at least 32 characters, then call `POST /api/v1/auth/bootstrap` once from the server machine. Remove the bootstrap secret after the owner account is created.

## Current scope

The server now provides process health endpoints, owner bootstrap, password login, revocable manager tokens, role-protected pairing invitations, one-use device enrollment, per-device credentials, and device heartbeats. It still does not expose remote device-control commands or financial-write endpoints.

For first-run owner setup, set `GameDesk__Cyber__BootstrapSecret` in the dedicated server process environment to a random secret of at least 32 characters. Call `POST /api/v1/auth/bootstrap` from loopback once with that secret, a username, display name, and a password of at least 12 characters. Remove the bootstrap secret after setup. The owner signs in using `POST /api/v1/auth/login`; subsequent Manager requests use the returned Bearer token. Pairing invitations are created through `POST /api/v1/devices/pairing-invitations`, expire after five minutes, and can be redeemed once at `POST /api/v1/devices/enroll`. The Agent receives its device credential once and must persist it using Windows DPAPI. Heartbeats are sent to `POST /api/v1/devices/heartbeat`.

The server remains loopback-bound by default. Non-loopback HTTP is rejected; LAN operation requires TLS configuration. Do not consider the PC Agent, Windows Manager, Launcher, remote commands, or the complete security lifecycle finished yet.
