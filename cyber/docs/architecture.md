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

The safe default remains loopback-only on `127.0.0.1:5180`. A controlled LAN
pilot mode is now available, but it is deliberately explicit and fail-closed:

- `GameDesk__Cyber__Network__Mode=Lan` enables LAN hosting.
- The server requires a currently valid Server Authentication certificate with an
  accessible private key in `LocalMachine\\My`, selected by thumbprint.
- LAN mode binds HTTPS only on the configured port. It does not create a parallel
  HTTP listener; remote plain HTTP is never accepted.
- `AllowedHosts` must include the DNS name used by Manager and Agent.
- The Server installer creates/reuses a non-exportable local certificate, runs the
  service under the restricted LocalService account with its unique Service SID enabled,
  grants that SID access to the Cyber data directory/private key, and adds a Domain/Private firewall rule scoped to
  `LocalSubnet`.
- Manager and Agent PCs must import the public certificate into
  `LocalMachine\\Root` after checking its thumbprint out of band. Agent installation
  requires an HTTPS URL and the normal one-time pairing flow.

This is a controlled self-signed-certificate pilot path, not yet a production PKI
solution. Certificate authority enrollment/rotation, signed MSI packaging, upgrade
and rollback orchestration, and physical LAN rollout validation remain outstanding.
The Windows Service hosts have automatic start and recovery-action installer
configuration. The existing Agent service runs as LocalSystem for device-level
operations; its exact command allowlist remains the security boundary.

No arbitrary remote shell, keyboard capture, password capture, stealth monitoring, or unauthenticated device-control endpoint is allowed.

## Backup and recovery

The Windows Server package includes offline backup and restore scripts for the
SQLite database and Game Depot. A backup is created while the Server service is
stopped; the manifest records every file path, size, and SHA-256 hash. Verification
rejects invalid Windows paths, reparse points, duplicate/unlisted files, and
missing or modified content. Restore verifies first, creates a pre-restore rollback
backup, replaces the database/Game Depot, verifies the restored inventory, and
checks Server health before completion.

These scripts do not encrypt backup content and do not include Server TLS private
keys/certificates, Agent DPAPI identities, client-PC installations, customer
Windows profiles, or session workspaces. Backup targets must be protected by
encrypted storage and access controls. The diagnostic exporter includes only
allowlisted non-secret settings and metadata; it excludes raw process environment,
credentials, private keys, event messages, and database contents.

## Scale and resilience

The first acceptance target is at least 50 connected PC clients. Use bounded heartbeat rates, asynchronous I/O, reconnect backoff with jitter, indexed device/session lookups, and bounded event fan-out. Validate using load tests rather than assuming capacity.

The server must continue session accounting when Manager closes. Agents must reconnect after a network outage. Commands must be safe under duplicate delivery. Acknowledged financial operations must be durable before success is returned.

## Repository boundary

Cyber source is isolated under `cyber/` on a feature branch. The Android project and its production update repository are unchanged. A later repository split can be done without changing the API contracts.


## Current implementation status — December 2026

### Server-authoritative session lifecycle
- The server owns session state, pricing snapshots, active-time calculations, and final charges.
- A background expiry worker scans prepaid running sessions every second.
- When a planned duration is reached, billable active time is capped at the purchased duration; the worker does not bill its scan delay.
- Device status returns to Online only when it was still Busy; Offline and Maintenance states are preserved.
- The manager can read active sessions and individual session history.

### Durable device command queue
- Manager commands are persisted with an idempotency key, creator identity, expiry, lease, attempt count, and execution result.
- Agents claim commands using their own device credential and acknowledge completion.
- Expired leases permit controlled redelivery; expired commands are not delivered.
- The supported command allowlist currently includes Restart, Shutdown, CancelShutdown, and RequestHealth.
- Restart and Shutdown are rejected while a device is Busy with an active session.
- Arbitrary shell or process commands are not supported.

### PC Agent and Launcher state channel
- Every approved game launch is created in a suspended state, assigned to a Windows Job Object configured with `KILL_ON_JOB_CLOSE`, and only then resumed. This prevents the game from spawning a child process before containment is active. Session expiry, loss of launch authorization, Launcher shutdown, or Launcher failure closes the job and terminates the game's remaining process tree. If Windows cannot assign the suspended process to the job, the process is terminated and launch is aborted.
- The Agent maintains separate heartbeat, command-polling, and session-state loops.
- The Agent polls session state for its own paired device only.
- The local Launcher state cache fails closed if no successful server refresh has been received for 12 seconds.
- The Agent exposes a local read-only named pipe to interactive Windows users. The pipe denies network logons and only supports GetState.
- The standalone WPF Launcher displays connection state, session state, and remaining time. It does not receive or store the device credential.

### Current limitations — not production-complete
- The Launcher game library is a placeholder; game catalog CRUD, per-device assignment, and approved game launching are not implemented yet.
- Full Windows kiosk enforcement / Assigned Access setup and administrator recovery workflow are not implemented yet. Full-screen UI alone is not a security boundary.
- The Server, Manager, Agent, and Launcher have CI build coverage; the Launcher has not yet been interactively validated on a physical Windows client.
- A 50-device physical LAN test, signed MSI/upgrade package, certificate authority integration and rotation, operational backup/restore rehearsal, and Android connected-mode regression tests remain required.
- The existing Android app and its production update channel must remain unchanged until its separate integration phase passes regression checks.

## Customer data isolation — mandatory production gap

The current Agent workspace cleanup is **not** full customer-data isolation. The Launcher and games still run under the interactive Windows account that starts the Launcher. Clearing `%ProgramData%\\GameDeskCyberSessions\\<deviceId>` does not clear that account's `%USERPROFILE%`, `%APPDATA%`, `%LOCALAPPDATA%`, browser data, or HKCU registry state.

Do not delete or reset the shop owner's Windows profile to work around this limitation. Until disposable customer profiles are implemented and verified, the Windows client must be described as providing only GameDesk-workspace cleanup, not complete customer-data removal. It is not production-ready for the requested privacy guarantee.

The accepted target design is documented in [ADR 0002 — Disposable Windows customer profiles](adr/0002-disposable-windows-customer-profiles.md). In that design, the Agent provisions one local standard account/profile per paid session, launches the game under that identity inside an Agent-owned Job Object, waits for the entire process tree to exit, unloads and deletes the profile by SID, then removes the temporary account. Failed cleanup is journaled, visible to staff, and blocks the next customer launch. The per-device ProgramData workspace remains supplemental only.

Kiosk lockdown is a separate layer. Do not configure Assigned Access or Shell Launcher as part of session expiry; require edition detection, a tested administrator recovery path, and rollback before enabling either.

**Status:** design accepted; implementation and physical Windows validation not started. See ADR 0002 for phases and acceptance criteria.

