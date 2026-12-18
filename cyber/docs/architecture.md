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


## Current implementation status — December 18, 2026

### Implemented in the Cyber feature branch

- The server is authoritative for connected-mode sessions, time calculation, pricing snapshots, expiry, and cleanup acknowledgement.
- Manager, Server, Agent, and Launcher projects build in Windows CI.
- The Manager supports device monitoring and maintenance, sessions and extensions, game catalog and per-PC installation configuration, Game Depot releases/deployments, cashier checkout, invoices, shifts, expenses, daily reports, managed staff accounts, and audit history.
- The Agent supports pairing, heartbeats, bounded device commands, game deployment, session-state polling, and local cleanup recovery.
- Approved game processes are created suspended, assigned to an Agent-owned Job Object with kill-on-close, and resumed only after assignment succeeds.
- Disposable customer profiles are implemented in the Agent: a per-session local standard account/profile is provisioned, the approved executable is launched under its token, and the process tree is terminated before profile unload/deletion. A protected lifecycle journal is written before account creation and updated across account/profile transitions. Recovery is driven only by journal records and verifies the account marker, SID, exact profile path, and Windows profile state before deletion; unreadable or unresolved journal state blocks local game launches.
- The server has a loopback-only safe default and an explicit HTTPS-only LAN pilot mode. Installer scripts provision a self-signed certificate, LocalService server service, LocalSystem Agent service, trust import, and restricted firewall rules.
- Offline backup/restore scripts verify path inventories and SHA-256 hashes, create a pre-restore rollback snapshot, and check server health after restore.

### Automated verification evidence

Commit `407438da09e3fe867779e07bbbc1e07bcedc8cbd` passed the Windows Cyber CI and Windows x64 test-package workflows on 2026-12-17. Cyber CI built the Server, Manager, Agent, and Launcher; ran business/checkout tests; exercised Launcher process containment; ran a real disposable customer game-process/profile lifecycle integration test; ran the profile-cleanup probe; and verified database migrations, owner login, pairing, and device heartbeat. The self-contained Windows x64 test-package artifact was created successfully.

These are CI-runner results. They do not prove compatibility with every shop PC, game, game launcher, security product, Windows edition, or a physical 50-device LAN.

### Remaining production blockers

1. **Kiosk lockdown:** no complete Assigned Access/Shell Launcher setup, edition-aware policy selection, administrator recovery workflow, or tested rollback. Full-screen Launcher UI is not a security boundary.
2. **Game-specific privacy policy:** profile deletion cannot remove data intentionally written to machine-wide/shared locations. Game eligibility and writable-data policy must be reviewed per title.
3. **Profile recovery hardening:** the ACL-protected journal and journal-driven recovery are implemented. New Windows CI coverage must verify corrupt data, ACL tampering, interrupted atomic writes, and cleanup failure at each lifecycle transition.
4. **Installer and upgrades:** current installation is a PowerShell pilot kit and ZIP artifact, not a signed MSI or production upgrade/uninstall/rollback system.
5. **Certificate lifecycle:** the LAN pilot uses a self-signed certificate; rotation, expiry handling, and safe re-trust orchestration remain manual.
6. **Backup confidentiality:** backups have manifest/hash verification but are not encrypted. TLS private keys, Agent DPAPI identities, customer profiles, and session workspaces are not included.
7. **Physical acceptance and scale:** test the disposable profile and representative titles on real supported Windows 10/11 client PCs, then run measured LAN/load testing for the 50-PC target.
8. **Android connected mode:** not implemented; preserve the existing standalone Android app and its separate production update channel.
9. **Business gaps:** refund flows and a dedicated customer CRM/history module are not implemented in the current Cyber API.

### Customer profile isolation

The old statement that Cyber only cleared a shared ProgramData workspace is obsolete. The Agent implements disposable per-session Windows accounts/profiles and starts the approved game under the disposable user's token. A LocalSystem/Administrators-protected journal is written before account creation and updated through profile creation, active use, and teardown. Startup recovery uses only journal entries, verifies the reserved account marker/SID/exact profile path and unloaded Windows profile state, and the Launcher pipe blocks new game launches when journal state is unreadable or unresolved. Cleanup is ordered around process-tree termination, profile unload/deletion, and account removal; failed cleanup is surfaced to the Manager and blocks session cleanup acknowledgement.

This is logical profile removal, not forensic SSD erasure or a promise to remove data intentionally stored in shared, machine-wide, external, or cloud locations. Do not delete or reset the shop owner's Windows profile to work around these limitations. Physical per-game validation and the durable journal remain required.

### Release boundary

The Cyber code remains isolated on `feature/cyber-depot-session-privacy`. The feature branch has not been merged into `main`, and no production release has been published. The existing Android application and `GameDesk-Updates` release channel remain outside this branch's production changes. Do not publish or merge until the remaining blockers above have explicit acceptance evidence.

