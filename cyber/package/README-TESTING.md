# GameDesk Cyber — Windows x64 Test Package

This is an early evaluation build, not a production installer and not approved for a live shop.

## Included
- Server/: local API server and SQLite persistence.
- Manager/: cashier/owner desktop application.
- Agent/: background PC agent binaries.
- Launcher/: customer-facing launcher binaries.
- Start-Demo.ps1: starts the local server, creates a first-run owner account, and opens Manager.
- Install-Server-Service.ps1, Install-Server-Trust.ps1, Install-Agent-Service.ps1, and Install-Manager.ps1: install the Windows pilot services/apps and trust the LAN certificate.

All components are published self-contained for Windows x64. A separate .NET runtime installation should not be needed.

## Quick test — one Windows PC
1. Extract the ZIP to a normal folder, for example C:\GameDeskCyberTest.
2. Open PowerShell in that folder.
3. Run: powershell -ExecutionPolicy Bypass -File .\Start-Demo.ps1
4. The script starts the server on loopback and opens Manager.
5. On first run it prints a generated owner password. Save it. The username is owner.
6. Keep the PowerShell window open while testing. Closing it stops the demo server.
7. In Manager, select **Generate PC pairing code**.
8. Open a second PowerShell window in the extracted folder and run:
   `powershell -ExecutionPolicy Bypass -File .\Configure-Agent-Demo.ps1`
9. Enter the six-digit code. Keep the suggested loopback URL for this same-PC demo.
10. The Agent runs in the foreground and should appear in Manager as an Online PC. Keep its PowerShell window open.

Run the Agent script under the same Windows account that will run the Agent. Its device credential is protected with Windows DPAPI CurrentUser.

## Controlled LAN pilot (Windows only)

The package now contains a PowerShell service-install kit. The Server runs as
restricted LocalService with a unique Service SID for its data/private-key ACLs;
the PC Agent runs as LocalSystem for its device-level tasks. This is not an MSI and
does not make the build production-approved.

1. On the server PC, run elevated PowerShell 7:
   `./Install-Server-Service.ps1 -ServerDnsName "CYBER-SERVER"`
2. Copy the generated `GameDeskCyberServer.cer` file to each Manager/Agent PC.
3. On every such PC, verify the thumbprint shown by the server installer and run:
   `./Install-Server-Trust.ps1 -CertificatePath ".\\GameDeskCyberServer.cer" -ExpectedThumbprint "<thumbprint>"`
4. On the Manager PC, run `./Install-Manager.ps1` and connect using
   `https://CYBER-SERVER:5180`.
5. Generate a pairing code in Manager. On each Agent PC run:
   `./Install-Agent-Service.ps1 -ServerUrl "https://CYBER-SERVER:5180" -PairingCode "123456" -DisplayName "PC-01"`

Use a DNS name that resolves on every shop PC. The server firewall rule applies only
to Domain/Private profiles and the local subnet. Importing the trust certificate
requires Administrator rights. The self-signed certificate is not automatically
renewed; when it is replaced, repeat the thumbprint verification and trust import
on all clients.

## Backup, restore, and diagnostics

Run these scripts from elevated PowerShell 7 on the Server PC:

```powershell
.\Backup-Cyber.ps1 -DestinationRoot "E:\GameDeskBackups"
.\Test-CyberBackup.ps1 -BackupPath "E:\GameDeskBackups\GameDeskCyber-<timestamp>-<id>"
.\Restore-Cyber.ps1 -BackupPath "E:\GameDeskBackups\GameDeskCyber-<timestamp>-<id>" -RollbackRoot "E:\GameDeskBackups\RestoreRollback"
.\Get-CyberDiagnostics.ps1 -OutputPath "E:\GameDeskBackups\Cyber-Diagnostics.json"
```

Backup temporarily stops the Server service and restarts it if it was running.
Restore verifies the source first and creates a separate pre-restore rollback backup.
Do not interrupt either operation or remove the backup drive while it is running.

Backups include the SQLite database and Game Depot with SHA-256 entries. They do not
include TLS private keys/certificates, Agent DPAPI identities, client-PC contents,
customer Windows profiles, or session workspaces. **Backup contents are not
encrypted by these scripts.** Protect the destination with BitLocker or another
encrypted, access-controlled storage layer. Do not use a shared/public folder.

Use `-DatabasePath` and `-GameDepotPath` on Backup and Restore if the Server uses
custom configured locations. Diagnostic reports contain only selected service
configuration and public certificate metadata; they exclude credentials, tokens,
connection strings, private keys, event messages, database contents, and customer
or session data.

## Important limitations
- This package is for single-PC local evaluation. The server binds to 127.0.0.1:5180 by default.
- LAN pilot mode is HTTPS-only and requires importing the server's self-signed certificate on each Manager/Agent PC. Do not expose the demo listener or remote HTTP.
- Configure-Agent-Demo.ps1 runs a foreground same-PC demo. Install-Agent-Service.ps1 is the LAN pilot path and installs the background Agent service.
- Wine is not a supported test environment for WPF, Windows DPAPI, or Windows Service behavior. Use a real Windows 10/11 x64 machine for UI and Agent verification.
- No real games, customer data, payment data, or production credentials should be used.
- The current 50-PC check is a simulated API test, not proof of 50 physical PCs under load.
- Back up the extracted folder before experimenting. The PowerShell service-install kit is not a signed MSI, migration installer, automatic updater, or production rollout package.

## Disposable customer-profile cleanup probe

On an isolated Windows 10/11 x64 test PC, run elevated PowerShell 7:

```powershell
./Test-CyberDisposableProfileCleanup.ps1
```

The probe creates one uniquely named, temporary standard local account, loads its profile,
writes synthetic marker files under that profile, waits until Windows reports the profile
unloaded, calls `DeleteProfileW` for that exact SID, verifies the profile registration and
directory are gone, and then removes the temporary account. It refuses to delete a profile
while Windows reports it as loaded. The script uses a unique GameDesk-owned test directory
and must not be run against a live customer profile.

This is an OS primitive smoke test only. It does **not** yet prove that the Agent can start
a game on the active desktop under a disposable token, contain every child process, or
finish cleanup after Agent/Launcher crashes. Those remain implementation and physical
Windows acceptance requirements. The full privacy guarantee is not available yet; the
current Launcher still starts games under its own interactive Windows account.

