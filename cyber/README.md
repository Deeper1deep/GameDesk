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
- `Install-Agent-Service.ps1`: configures the paired HTTPS server URL, installs
  the PC Agent as an automatic Windows Service, and installs the customer Launcher
  with an interactive-session watchdog that restarts its UI if the process exits.
  The Agent runs as LocalSystem for its explicitly allowlisted device-level operations
  and protects its enrolled credential with DPAPI CurrentUser.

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

Run elevated PowerShell 7 on the Server PC. Recommended encrypted workflow:

```powershell
.\Backup-CyberEncrypted.ps1 -DestinationRoot "E:\GameDeskEncryptedBackups"
.\Test-CyberBackupEncrypted.ps1 -EncryptedBackupPath "E:\GameDeskEncryptedBackups\GameDeskCyber-<timestamp>-<id>.gdbak"
.\Restore-CyberEncrypted.ps1 -EncryptedBackupPath "E:\GameDeskEncryptedBackups\GameDeskCyber-<timestamp>-<id>.gdbak" -RollbackEncryptedRoot "E:\GameDeskEncryptedBackups\RestoreRollbacks"
.\Get-CyberDiagnostics.ps1 -OutputPath "E:\GameDeskEncryptedBackups\Cyber-Diagnostics.json"
```

Encrypted backup creation asks for a password and confirmation. Verification and restore ask for that same password. The restore command verifies authentication and the SHA-256 manifest before stopping the Server; it creates a pre-restore rollback snapshot and re-encrypts that snapshot before cleanup. If rollback encryption fails, the protected plaintext snapshot is retained under ProgramData and the command warns rather than deleting it.

The plaintext Backup-Cyber.ps1 / Test-CyberBackup.ps1 / Restore-Cyber.ps1 commands remain available for legacy controlled workflows; they do not encrypt their output.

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
**Encrypted backups are now supported.** For off-machine or removable-media copies, use the encrypted commands below. They create a chunked AES-256-GCM authenticated container, derive a 256-bit key with PBKDF2-HMAC-SHA-256 (600,000 iterations), and authenticate every data chunk, the header, and the terminal record. The existing SHA-256 manifest is checked after authenticated decryption; it provides an additional file inventory/integrity check, not the encryption itself.

The encryption password must be at least 12 UTF-8 bytes. It is prompted as a SecureString, is never written to the backup, and cannot be recovered if lost. Keep it in a password manager or separate secure location, not beside the backup.

Encrypted commands keep short-lived plaintext staging under %ProgramData%\\GameDeskCyberEncryptedBackupStaging with ACLs limited to LocalSystem and local Administrators. The plaintext temporary archive and staging folders are deleted after success, but this is not forensic secure erasure. If encryption or cleanup fails, a verified plaintext staging copy may be retained in that protected directory and must be handled deliberately.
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

The current Cyber branch contains a working Windows/LAN foundation with automated Windows CI coverage:

- **Sessions:** server-authoritative start, pause, resume, extension, end, prepaid expiry, saved pricing snapshots, idempotent extension requests, cleanup acknowledgement, and staff-visible stalled-cleanup recovery.
- **Devices:** one-use pairing invitations, enrolled device credentials, heartbeats, health reporting, maintenance mode, and a durable command queue. The command allowlist is limited to health requests, restart, shutdown, and cancellation of a pending shutdown; arbitrary shell or process execution is not supported.
- **Games:** game-catalog create/update, per-device installation configuration, central release upload, deployment targeting, resumable downloads, SHA-256 verification, staged application, and rollback of failed file operations.
- **Cashier operations:** completed-session checkout, invoices and receipt printing, shift open/close, expenses, and daily reports.
- **Staff and audit:** Owner/Manager/Cashier accounts, role restrictions, password reset, and audit history.
- **Customer privacy:** the Agent creates a separate temporary standard Windows account/profile for a paid session and launches the approved game under that account. Cleanup removes the disposable profile and account after the contained process tree exits; the separate GameDesk workspace is also cleared.

The protected customer-profile journal, journal-driven crash recovery, and fail-closed Launcher gate passed the Windows Cyber CI workflow on commit `8493bfff01eca731de827024fd2893da04bc8c10` (2026-12-18). That run passed the real LocalSystem disposable-session process/profile lifecycle test, the Windows profile cleanup probe, and the end-to-end migration/owner-login/pairing/heartbeat/Game Depot deployment smoke test. The Windows x64 evaluation package also built successfully on the same commit. These automated checks do not replace physical shop-PC acceptance.

The following are **not complete** and must remain release blockers until implemented and verified:

- Full kiosk application lockdown. A reversible per-user Shell Launcher setup/restore path now exists for supported Enterprise/Education/IoT Enterprise editions, but AppLocker/WDAC allow-list policy, escape-path restrictions, and physical recovery acceptance are not implemented or verified yet.
- Title-specific writable-data isolation for games that write outside the disposable profile (for example, machine-wide ProgramData, public folders, shared saves, or launcher/cloud state). The fail-closed per-PC review gate is implemented, but an operator review record does not itself redirect or prevent those writes.
- Additional failure-injection coverage for corrupt journal content, ACL tampering, interrupted writes, and every cleanup transition. The LocalSystem/Administrators-protected lifecycle journal and journal-driven recovery are implemented; the new Windows CI run must pass before treating this change as verified.
- A signed MSI installer, safe upgrade/uninstall/rollback orchestration, and production signing.
- Certificate lifecycle automation. The current LAN pilot uses a self-signed certificate and requires verified manual trust installation on Manager/Agent PCs when the certificate changes.
- Scheduled encrypted backups, password/key rotation, and a documented lost-password recovery policy. Authenticated encrypted manual backup/verify/restore commands are now implemented; they require an independently stored password and are not yet scheduled or remotely monitored.
- Physical Windows 10/11 acceptance on the shop's actual hardware and representative games, followed by a measured 50-client LAN/load test.
- Android connected-mode integration and regression testing. The existing Android standalone app and its production update channel must remain unchanged until that separate phase is approved.
- Refund workflows and a customer CRM/account-history module.

The current package is an evaluation/pilot ZIP, not a production installer. Do not use it with real customer data or expose the server beyond a controlled LAN pilot.



## Kiosk readiness discovery (read-only)

The Windows package includes `Test-CyberKioskReadiness.ps1`. Run it from PowerShell on
each intended customer PC to produce a JSON report of Windows edition support,
Assigned Access / Shell Launcher availability, UAC state, console-vs-RDP context,
administrator recovery membership (count only), current Winlogon shell, and Agent
service state:

```powershell
.\Test-CyberKioskReadiness.ps1
```

This is discovery only. It does not enable Windows features, change registry or
Winlogon, create accounts, configure a kiosk, change the active shell, or disable
keyboard shortcuts. A report is not authorization to lock down a PC. Shell Launcher
and Assigned Access have different edition requirements and recovery behavior; choose
one design after testing a dedicated Windows PC with an independently verified admin
recovery path. Shell Launcher by itself is not an application lockdown: Microsoft documents that it does not prevent access to other desktop applications or system components. Any selected shell design must include separately tested application restrictions and a proven administrator recovery route. See [Assigned Access requirements](https://learn.microsoft.com/en-us/windows/configuration/assigned-access/overview) and [Shell Launcher overview](https://learn.microsoft.com/en-us/windows/configuration/shell-launcher/).

### Reversible Shell Launcher pilot

The package includes Set-CyberKioskShell.ps1 and Restore-CyberKioskShell.ps1 for supported
Windows Enterprise, Education, and IoT Enterprise client editions. The setup tool
requires a dedicated standard local kiosk account, a separate enabled local
administrator recovery account, an installed protected Launcher under Program Files,
and the Shell Launcher optional features already enabled. It saves the previous
per-user/default shell state under ProgramData with SYSTEM/Administrators-only ACLs,
sets GameDesk Launcher only for the kiosk account, and keeps the named recovery
administrator on Explorer. The restore tool restores the prior shell state.

This is a shell-selection pilot only. Microsoft explicitly states Shell Launcher does
not prevent access to other desktop applications or system components; AppLocker/WDAC
or another tested application-restriction policy is still required. The scripts do not
apply those restrictions or disable hotkeys. Do not enable the shell on a live customer
PC until the separate admin login has been physically verified, the setup has been
previewed with -WhatIf, the rollback state is secured, and physical-console acceptance
covers sign-in, logout, shell exit/restart, Agent reconnect, game launch/exit, and
emergency administrator recovery.

The full kiosk application lockdown therefore remains a release blocker until the
allow-list/restriction policy is implemented and validated on target hardware.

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

## Customer session data cleanup and profile isolation

At session start, the Agent provisions a uniquely named local standard account for that paid session, captures its SID, loads its Windows profile, and creates the approved game process under that user's token in the active interactive session. The game process is created suspended, assigned to an Agent-owned Windows Job Object with kill-on-close containment, and resumed only after containment succeeds.

At session end, expiry, or loss of valid launch authorization, the Agent ends the contained process tree before unloading and deleting the disposable profile. The account is removed only after profile cleanup is verified. The separate GameDesk workspace under:

    %ProgramData%\GameDeskCyberSessions\<device-id>

is also cleared and its completion is acknowledged to the server. If cleanup fails, the Agent reports the failure; the server keeps cleanup pending and blocks a new paid session until a verified completion or an explicit staff recovery decision.

The customer profile is disposable, but this is **not forensic secure erasure** and it does not remove data that a game or launcher intentionally writes outside the profile, such as machine-wide ProgramData, shared folders, external drives, cloud accounts, or server-side records. The cleanup process must never delete the shop owner's Windows profile, shared shop data, installed games, the Cyber database, invoices, or audit history.

Every game installation on every PC now starts **unreviewed**. The Manager must record a per-PC review of the exact executable, working directory, launch arguments, save locations, caches, and registry writes before the game can appear in the customer's launch list. The Agent independently rejects an unreviewed launch grant. Changing launch settings or successfully deploying a new Game Depot build clears the previous approval and requires a new review. See [Per-game customer-data review](docs/customer-data-review.md) for the required procedure and review-note standard.

This approval gate is an operator review record, not a kernel-enforced sandbox. It prevents unknown/unreviewed installations from launching through GameDesk, but it does not stop an approved game from writing to another location when Windows permissions allow it. Games that write to machine-wide or shared locations must remain unreviewed until a tested title-specific redirection or per-session access-control policy exists. A physical test on the shop's own Windows edition and each supported game/launcher is still required before production use.

The Agent writes a durable lifecycle record before creating each temporary account, then records the account SID, logon SID, exact Windows profile path, interactive session ID, and each cleanup state. The journal contains no password, token, or customer content. Its directory/file ACLs are restricted to LocalSystem and local Administrators, and updates use flushed temporary files with atomic replacement. Startup recovery uses only journaled identities, verifies the live account marker/SID and exact Windows profile registration, rejects reparse points and loaded/referenced profiles, and never deletes an unjournaled Windows account. An unreadable/corrupt journal or unresolved record blocks the local game-launch pipe until cleanup can be verified.

The Windows CI integration tests exercise a real disposable standard account/profile and game process on a GitHub-hosted Windows runner. A physical test on the shop's own Windows edition, actual Agent service account, representative games, platform launchers, and real profile/data paths is still required before production use.

### Session extension

Managers can extend a running or paused session by 1 to 1440 whole minutes.
The saved hourly rate for that session remains in effect. Extensions are serialized
against automatic expiry and recorded in the session event ledger with the operator,
time, active-time checkpoint, and added duration. A repeated request with the same
idempotency key cannot add time twice; reusing that key with a different amount is
rejected. A session can have a planned duration of up to seven days in total.


## One-click Windows installer

The Windows package now includes `GameDesk-Cyber-Setup.exe`, a self-contained .NET 10
installer for Windows 10/11 x64. Run it normally; Windows requests administrator
approval through UAC. It embeds the Server, Agent, Manager, and Launcher payload and
does not invoke PowerShell or require a separately installed .NET runtime.

The installer configures the Server and Agent Windows services, creates/reuses the
LAN TLS certificate, trusts that certificate on the local PC, applies the service
and data ACLs, opens the HTTPS firewall port only for Domain/Private profiles and
the local subnet, installs Manager shortcuts, and registers an uninstall entry.
Uninstall removes the services, firewall rule, shortcuts, certificate trust and
application files. Shop data and backups under ProgramData are deliberately retained.

For a new shop, leave the pairing-code field empty on the first installation. The
wizard creates the first Owner account from the credentials entered there, then
opens Manager. Sign in with that account and create a one-time device invitation.
Run the same Setup.exe again with that six-digit invitation to enroll this PC's
Agent; the Agent service waits safely while no pairing code is configured. The
one-time bootstrap secret is removed from the service configuration after the
Owner is created. The Manager sign-in address is `https://SERVER-DNS-NAME:5180`. Use a DNS name resolvable
by all shop PCs and matching the server certificate.

`Start-Demo.ps1` remains unchanged for the local loopback demo. The legacy PowerShell
installation scripts remain in the package for controlled troubleshooting and
existing pilot workflows; they are not used by Setup.exe.
