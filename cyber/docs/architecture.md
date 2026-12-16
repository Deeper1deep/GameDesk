# GameDesk Cyber — Architecture

## Product topology

A dedicated Windows Server PC hosts the authoritative local application service and database. Manager workstations, Windows client PCs, and optionally connected Android devices communicate with it over the shop LAN.

The dedicated server is not the cashier workstation. Closing Manager must not stop active session accounting.

## Components

### Dedicated Server

A Windows Service hosting the ASP.NET Core application. It owns connected-mode device registration, sessions, pricing snapshots, command receipts, audit events, and business transactions. It must recover its state from durable storage after restart.

### Windows Manager

A separate desktop application for the owner/cashier. It displays devices, sessions, customers, POS, inventory, reports, employees, software deployment, and server health. It never owns the authoritative session clock.

### PC Agent

A Windows background service installed per client PC. It maintains device identity, heartbeat, health snapshots, command receipt/execution status, and controlled communication with the interactive Launcher.

### GameDesk Launcher

A separate interactive application running in the customer's Windows user session. It shows the approved game library, session time, notices, and expiry state. It communicates with the Agent through a restricted local IPC channel. A Windows Service must not attempt to show UI in Session 0.

### Android

The existing Android application remains standalone-capable. Connected mode is optional and uses a versioned API. It must not connect to or share the server's SQLite file directly.

## Language and UI decision

Use C#/.NET 10 LTS for server, Windows Manager, PC Agent, and Launcher. Use ASP.NET Core for server APIs, Worker Services/Windows Service hosting for background processes, and WPF/MVVM for the desktop UIs. Continue using Kotlin/Jetpack Compose for Android.

Rust is technically capable of Windows integration, but is not selected for the initial implementation because 50 client PCs do not justify the added cross-language/tooling boundary. Reconsider Rust only for a measured, isolated component with a demonstrated performance need.

## Initial technology decisions

- Target framework: .NET 10 LTS, with current monthly servicing patches.
- Server: ASP.NET Core minimal APIs and hosted background services.
- Persistence: EF Core with SQLite for the first local deployment.
- Real-time events: SignalR after authentication and authorization are implemented.
- Windows integrations: separate .NET Worker Service and interactive desktop processes.
- Desktop UI: WPF with MVVM for stable Windows-specific workflows.
- Android: retain Kotlin, Jetpack Compose, Room, and the current standalone architecture.

## Data ownership

- Dedicated server database is authoritative for connected-mode sessions and transactions.
- Android Room remains authoritative for standalone-mode data.
- A connected Android write must be an explicit authenticated API operation.
- No direct database-file sharing.
- No automatic full-snapshot overwrite of active server data.
- Synchronization uses stable IDs, API versions, idempotency keys, audit records, explicit conflict handling, and verified backups.

## Authentication and device enrollment

- First-run Owner bootstrap is loopback-only and requires an out-of-repository secret supplied through the server environment.
- Manager passwords use salted PBKDF2-SHA256 verifiers; plaintext passwords are never persisted.
- Manager access tokens are random 256-bit opaque credentials; only SHA-256 hashes are stored. Sessions expire after eight hours and support revocation.
- Role authorization protects device pairing and management operations.
- Device pairing invitations are one-use, six-digit codes with a five-minute expiry.
- Each enrolled Agent receives a unique device credential once; the server stores only its hash.
- Agent credentials must be stored using Windows DPAPI, never in plain-text files or logs.
- Authentication and enrollment endpoints are rate-limited.
- Non-loopback HTTP is rejected. LAN operation remains disabled until TLS provisioning and firewall configuration are available.

This is a foundation: remote device commands, certificate lifecycle, full audit coverage, and device revocation UI still need implementation.

## Session timing and crash recovery

The server is the only billing authority. Client-reported time is informational only.

A session stores a durable start/segment record, accumulated active duration, immutable rate/rounding/minimum-charge snapshots, and every state transition. In-process timing uses a monotonic clock. Durable checkpoints and a documented restart-recovery rule are required because a monotonic clock value cannot be reused after a server reboot. Wall-clock changes must be detected and must never silently grant free time or create duplicate charges.

## Network and security boundary

The initial server binds to loopback only. LAN binding is disabled until all of the following exist:

1. TLS with provisioned/pinned server identity.
2. Explicit device enrollment and revocation.
3. User authentication and role-based authorization.
4. Per-device credentials protected with Windows DPAPI/Credential Manager.
5. Authenticated commands with unique IDs, expiry, idempotency, and acknowledgements.
6. Audit logging for administrative and financial actions.
7. Firewall documentation and an installer-time LAN configuration flow.

No arbitrary remote shell, keyboard capture, password capture, stealth monitoring, or unauthenticated device-control endpoint is allowed.

## Scale and resilience

The first acceptance target is at least 50 connected PC clients. Use bounded heartbeat rates, asynchronous I/O, reconnect backoff with jitter, indexed device/session lookups, and bounded event fan-out. Validate using load tests rather than assuming capacity.

The server must continue session accounting when Manager closes. Agents must reconnect after a network outage. Commands must be safe under duplicate delivery. Acknowledged financial operations must be durable before success is returned.

## Repository boundary

Cyber source is isolated under `cyber/` on a feature branch. The Android project and its production update repository are unchanged. A later repository split can be done without changing the API contracts.
