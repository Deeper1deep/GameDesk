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

The initial server binds to loopback only. Do not expose it to the LAN until authenticated transport, device enrollment, firewall configuration, and TLS certificate provisioning are implemented and tested.

## Current scope

The initial server provides process liveness/readiness endpoints and a versioned SQLite schema foundation. The domain library now carries the first exact billing implementation with regression vectors from Android. The server deliberately does not expose device-control or financial-write endpoints yet. Those operations must not be enabled before authentication, authorization, idempotency, audit logging, and recovery rules are implemented.
