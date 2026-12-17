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

## LAN pilot installation

The default server listener is now explicit and safe: it binds only to loopback on
`127.0.0.1:5180`. Remote HTTP is rejected.

For a controlled Windows LAN pilot, the server can run in `Lan` mode. It binds to
all interfaces using HTTPS only and refuses to start unless it can load a currently
valid Server Authentication certificate with an accessible private key from
`LocalMachine\\My`.

The Windows x64 package includes:

- `Install-Server-Service.ps1`: installs the Server as an automatic Windows Service
  under the restricted built-in LocalService account with a unique enabled Service SID,
  creates/reuses a non-exportable TLS certificate, and grants only that Service SID
  access to the database/Game Depot and certificate private key, and opens TCP only for the local subnet on Domain/Private firewall profiles.
- `Install-Server-Trust.ps1`: verifies the certificate thumbprint supplied out of
  band, then trusts the public certificate in `LocalMachine\\Root` on a Manager/Agent PC.
- `Install-Manager.ps1`: copies Manager and adds a Start Menu shortcut.
- `Install-Agent-Service.ps1`: configures the paired HTTPS server URL and installs
  the PC Agent as an automatic Windows Service. The Agent runs as LocalSystem for
  its explicitly allowlisted device-level operations and protects its enrolled
  credential with DPAPI CurrentUser.

Typical pilot order:

1. On the dedicated server PC, extract the package and run
   `Install-Server-Service.ps1 -ServerDnsName "CYBER-SERVER"` from elevated PowerShell 7.
   Use a DNS/host name that all shop PCs can resolve.
2. Copy `GameDeskCyberServer.cer` to each Manager/Agent PC. Run
   `Install-Server-Trust.ps1 -CertificatePath ".\\GameDeskCyberServer.cer" -ExpectedThumbprint "<printed-thumbprint>"`
   as Administrator. Verify the thumbprint against the server console before trusting it.
3. On the Manager PC, run `Install-Manager.ps1`, open the app, and sign in using
   `https://CYBER-SERVER:5180`.
4. Generate a pairing code in Manager. On the target PC, run
   `Install-Agent-Service.ps1 -ServerUrl "https://CYBER-SERVER:5180" -PairingCode "123456" -DisplayName "PC-01"`
   before the five-minute invitation expires.

The firewall rule is restricted to Domain/Private profiles and the local subnet.
A Windows network currently marked Public will not be opened by this installer.
Do not use the loopback demo script at the same time as the installed service.

This is a PowerShell service-install kit, not an MSI or a signed production installer.
It does not yet provide certificate authority integration/automatic certificate
rotation, signed upgrade packages, a repair/uninstall UI, or a physical 50-PC rollout
rehearsal. The Server/Agent must be validated on the actual shop Windows network
before any live customer or payment data is used.

## Backup, restore, and diagnostics (Windows Server)

The Windows test package includes offline backup and restore scripts for the Server's
SQLite database and Game Depot.

Run elevated PowerShell 7 on the Server PC:

```powershell
.\Backup-Cyber.ps1 -DestinationRoot "E:\GameDeskBackups"
.\Test-CyberBackup.ps1 -BackupPath "E:\GameDeskBackups\GameDeskCyber-<timestamp>-<id>"
.\Restore-Cyber.ps1 -BackupPath "E:\GameDeskBackups\GameDeskCyber-<timestamp>-<id>" -RollbackRoot "E:\GameDeskBackups\RestoreRollback"
.\Get-CyberDiagnostics.ps1 -OutputPath "E:\GameDeskBackups\Cyber-Diagnostics.json"
```

- Backup stops the Server service while copying the SQLite database (including any
  SQLite sidecar files) and the Game Depot. It restarts the service if it was running.
- Every backed-up file is recorded in `manifest.json` with byte length and SHA-256.
  Verification checks the hashes, rejects unsafe paths/reparse points, and rejects
  both missing and unlisted files.
- Restore verifies the source before changing live data, creates a separate
  pre-restore rollback backup, stops the service, restores the database and mirrors
  the Game Depot, then verifies the restored files and Server health. If restore
  fails after changes begin, it attempts to put the pre-restore snapshot back.
- The scripts are manual operations; they do not yet schedule recurring backups.
  Use a different physical disk or protected network backup target where practical.
- **Backups are not encrypted by these scripts.** The database can contain sensitive
  customer and business records. Store the destination on an encrypted volume or
  other access-controlled storage and limit who can read it.
- The backup contains the Server database and Game Depot only. It does not include
  the TLS private key/certificate store, Agent DPAPI identities, client-PC data,
  customer Windows profiles, or session workspaces. After moving the Server to a
  different PC, create/reconfigure its TLS certificate and re-trust the public
  certificate on each Manager/Agent PC.
- For a custom database path or `GameDepot:RootPath`, pass the matching
  `-DatabasePath` and `-GameDepotPath` to both Backup and Restore.

`Get-CyberDiagnostics.ps1` writes a JSON support report with Server/Agent service
status, health, allowlisted non-secret network settings, public certificate metadata,
firewall scope, disk/database metadata, and event IDs/timestamps. It deliberately
excludes passwords, tokens, bootstrap secrets, connection strings, process
environment, private keys, event messages, database contents, customer names, and
session contents.

## Current scope

The server now provides process health endpoints, owner bootstrap, password login, revocable manager tokens, role-protected pairing invitations, one-use device enrollment, per-device credentials, device heartbeats, and a durable per-device command queue. The currently implemented remote commands are limited to health requests, restart, shutdown, and cancellation of a pending shutdown. The Manager can also put an enrolled PC into maintenance; this blocks new paid sessions, survives heartbeats, and cannot be enabled while a session is active. Financial-write endpoints, cash shifts, invoices, refunds, customer accounts, and staff administration are still outside the current scope.

For first-run owner setup, set `GameDesk__Cyber__BootstrapSecret` in the dedicated server process environment to a random secret of at least 32 characters. Call `POST /api/v1/auth/bootstrap` from loopback once with that secret, a username, display name, and a password of at least 12 characters. Remove the bootstrap secret after setup. The owner signs in using `POST /api/v1/auth/login`; subsequent Manager requests use the returned Bearer token. Pairing invitations are created through `POST /api/v1/devices/pairing-invitations`, expire after five minutes, and can be redeemed once at `POST /api/v1/devices/enroll`. The Agent receives its device credential once and must persist it using Windows DPAPI. Heartbeats are sent to `POST /api/v1/devices/heartbeat`.

The server remains loopback-bound by default. Non-loopback HTTP is rejected; LAN operation requires TLS configuration. Do not consider the PC Agent, Windows Manager, Launcher, remote commands, or the complete security lifecycle finished yet.

## Central Game Depot

Game releases are stored once on the dedicated server, outside SQLite, under
%ProgramData%\GameDesk\Cyber\GameDepot by default. The database stores only release
metadata, SHA-256 hashes, the per-file manifest, and per-PC deployment state.

A release is a ZIP whose contents are relative to the configured game installation's
WorkingDirectory. Do not wrap all files in an extra top-level folder. Upload it once
from a Windows PC with PowerShell 7:

    ./package/Publish-GameRelease.ps1 -ServerUrl "https://YOUR-SERVER" -AccessToken "MANAGER_ACCESS_TOKEN" -GameId "GAME-GUID" -Version "1.2.0" -PackagePath "D:\GameBuilds\MyGame-1.2.0.zip"

When no DeviceId is supplied, the release is queued for all enabled PCs that have an
enabled installation configured for that game. Supplying one or more DeviceId values
targets only those PCs. The Manager token must have the Owner or Manager role.

The server checks archive paths, file count and expanded size, rejects symbolic links
and unsafe Windows paths, and builds a SHA-256 manifest for every file. The Agent
downloads the package from the local server using resumable HTTP range requests, verifies
the package and every extracted file, then stages and applies only manifest-managed files.
Files from the previous GameDesk-managed manifest that disappeared from the new release
are removed; files not previously managed by GameDesk are left untouched. A per-attempt backup is
kept while the update is applied so a failed file operation can restore the previous
contents. If automatic rollback itself cannot complete, the recovery files are retained
in the Agent's backup directory and the failure message is shown in the Manager. The Agent waits until the device has no running or paused customer session and
the configured game process is closed. The server also blocks a new session while a
deployment lease is active. Deployment attempts and results are available from the
Game Depot API at GET /api/v1/games/{gameId}/deployments.

The first version transfers a complete ZIP package to each target PC. The server stores
only one source package; each PC downloads the same package across the shop LAN. File-level
delta transfer and peer caching are later optimizations, not part of this first pass.
Game files must only be distributed where the applicable game license and platform terms
allow it; this mechanism does not bypass Steam, publisher, or other DRM/account checks.

## Customer session data cleanup

At session end or prepaid-time expiry, the server clears the stored customer display name
while keeping the session's time, charge and event history for accounting. The Agent then
clears the dedicated local workspace:

    %ProgramData%\GameDeskCyberSessions\<device-id>

The directory is created by the Windows Agent under ProgramData. While a session
is active, Authenticated Users receive Modify access so the Windows service and interactive
Launcher/game process can use the same workspace. It is exposed to each launched game as
the GAMEDESK_SESSION_DATA environment variable. The Launcher also redirects TEMP, TMP and
XDG_CACHE_HOME into the workspace where applications honor those variables. Put
session-specific downloads, temporary exports, browser data for a kiosk browser, and other
customer-created temporary files in this workspace. After the Launcher observes session end, the Agent deletes the contents and recreates
the empty directory with write access removed, then acknowledges cleanup to the server. The server refuses a new session until that acknowledgement is stored. This is also
required on a PC's first startup after the privacy feature is installed, so old local
session data cannot slip into a new customer's session.
If the device is offline or cleanup fails, the new session remains blocked and cleanup is
retried after the Agent reconnects.

This deliberately does not recursively erase a complete Windows user profile, browser
profiles used for persistent shop logins, Documents or Downloads outside this managed
workspace, installed games, or game-save folders. Those locations can contain shop data,
licenses, and data belonging to other users. For a true public-PC reset, use a dedicated kiosk Windows account and configure customer-
facing applications to store per-session data in GAMEDESK_SESSION_DATA; do not point the
workspace at a shared profile root. This managed workspace is not a general-purpose
Windows profile reset, and applications must explicitly use it for their temporary data.

Before the first real 50-PC rollout, validate one PC with the actual Agent service account,
Launcher account, game install path, package, and file permissions. The current simulation
does not prove physical 50-PC transfer throughput.

### Session extension

Managers can extend a running or paused session by 1 to 1440 whole minutes.
The saved hourly rate for that session remains in effect. Extensions are serialized
against automatic expiry and recorded in the session event ledger with the operator,
time, active-time checkpoint, and added duration. A repeated request with the same
idempotency key cannot add time twice; reusing that key with a different amount is
rejected. A session can have a planned duration of up to seven days in total.
