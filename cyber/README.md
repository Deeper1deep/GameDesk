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

## Workspace

- \`src/GameDesk.Cyber.Server\`: dedicated local server foundation.
- \`docs/architecture.md\`: system boundaries and architectural decisions.
- \`docs/phase-0-audit.md\`: findings from the existing Android repository.

The Windows Manager, PC Agent, Launcher, and Android connector will be added in later implementation phases after the server contracts and security model are reviewed.

## Development

Prerequisite: .NET 10 SDK.

From this directory:

    dotnet restore src/GameDesk.Cyber.Server/GameDesk.Cyber.Server.csproj
    dotnet build src/GameDesk.Cyber.Server/GameDesk.Cyber.Server.csproj --no-restore

The initial server binds to loopback only. Do not expose it to the LAN until authenticated transport, device enrollment, firewall configuration, and TLS certificate provisioning are implemented and tested.

## Current scope

The initial server provides process liveness/readiness endpoints and a versioned SQLite schema foundation. It deliberately does not expose device-control or financial-write endpoints yet. Those operations must not be enabled before authentication, authorization, idempotency, audit logging, and recovery rules are implemented.
