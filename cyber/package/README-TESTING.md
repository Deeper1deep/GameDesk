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

## One-click installer

`GameDesk-Cyber-Setup.exe` installs the server and the PC agent as Windows services, creates the
shop HTTPS certificate, opens the firewall port, creates the owner account and pairs this PC, in one
run. Double-click it and approve the Windows elevation prompt.

- Leave the pairing code empty on the first PC. The installer creates the owner account and the
  pairing invitation itself; fill the code only when adding another PC to an existing server.
- The owner password must be at least 12 characters.
- The install window stays open for the whole run and prints every step. If a step fails it names the
  step, shows the error in Arabic, and points at the log file. It never closes silently.
- Logs: `%ProgramData%\GameDesk\Cyber\Logs\setup-<date>-<time>.log`.
- On failure the extracted files are kept under `%TEMP%\GameDeskCyberSetup-<id>` so the failure can
  be inspected.

Unattended run, from an elevated prompt (this is what CI uses):

    GameDesk-Cyber-Setup.exe --silent --host PC-NAME --device PC-NAME ^
        --owner-user owner --owner-name "Shop Owner" --password "a long password"

Exit code 0 means both services are installed and the server answered `health/ready`.
`GameDesk-Cyber-Setup.exe --uninstall --silent` removes them again.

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

Run these commands from elevated PowerShell 7 on the Server PC. Recommended encrypted workflow:

```powershell
.\Backup-CyberEncrypted.ps1 -DestinationRoot "E:\GameDeskEncryptedBackups"
.\Test-CyberBackupEncrypted.ps1 -EncryptedBackupPath "E:\GameDeskEncryptedBackups\GameDeskCyber-<timestamp>-<id>.gdbak"
.\Restore-CyberEncrypted.ps1 -EncryptedBackupPath "E:\GameDeskEncryptedBackups\GameDeskCyber-<timestamp>-<id>.gdbak" -RollbackEncryptedRoot "E:\GameDeskEncryptedBackups\RestoreRollbacks"
```

Backup temporarily stops the Server service while it copies SQLite and Game Depot,
then restarts it if it was running. The encrypted wrapper verifies the plaintext
manifest, creates an authenticated AES-256-GCM container, and removes the plaintext
staging copy after successful encryption. Verification and restore decrypt only inside a per-operation SYSTEM/Administrators-only ProgramData staging area. The intermediate plaintext ZIP is also created inside that protected area (never the shared %TEMP%) and removed in a finally block; the enclosing staging tree is cleaned up after the operation. Restore checks every manifest hash before changing live data.
Restore verifies authentication and file hashes before stopping the Server, then
creates a pre-restore rollback snapshot and encrypts that snapshot before cleanup.
Do not interrupt either operation or remove the backup drive while it is running.

The encrypted file uses PBKDF2-HMAC-SHA-256 with 600,000 iterations and a 256-bit key.
Use a password of at least 12 UTF-8 bytes. The password is not stored in the backup;
loss of the password means the encrypted backup cannot be recovered. Store it
independently in a password manager or other secure location. Do not save it beside
the backup.

Plaintext Backup-Cyber.ps1 / Test-CyberBackup.ps1 / Restore-Cyber.ps1 commands remain
available for legacy controlled workflows, but those files/folders are not encrypted.

Backups include the SQLite database and Game Depot only. They do not include TLS
private keys/certificates, Agent DPAPI identities, client-PC contents, customer
Windows profiles, or session workspaces. The encrypted wrapper uses temporary
plaintext staging under %ProgramData%\\GameDeskCyberEncryptedBackupStaging, protected
by LocalSystem/Administrators ACLs. Deleting temporary files is not forensic secure
erasure; use BitLocker on the system volume as an additional layer. If encryption or
cleanup fails, a verified plaintext copy may be retained in the protected staging
folder and the script warns rather than silently removing it.

Use `-DatabasePath` and `-GameDepotPath` on Backup and Restore if the Server uses
custom configured locations. Diagnostic reports contain only selected service
configuration and public certificate metadata; they exclude credentials, tokens,
connection strings, private keys, event messages, database contents, and customer
or session data.



## AppLocker readiness discovery

Run `./Test-CyberAppLockerReadiness.ps1` in PowerShell on each proposed customer PC.
It inspects the effective AppLocker rule collections, each collection's enforcement mode,
the availability of AppLocker policy commands, and the Application Identity service state.
Its JSON report contains no local account names, credentials, policy rule contents, or
customer data.

This is strictly read-only. It does not create or apply an allow-list, change AppLocker
enforcement modes, start or reconfigure Application Identity, change registry values,
or enable Windows features. A report showing an enforced collection is not proof that
the exact game launchers, anti-cheat components, updates, controller utilities, Windows
recovery paths, or customer exit flow work. Those require a separately reviewed
application allow-list and physical acceptance testing. Do not enable enforcement using
a broad path rule that points to a customer-writable directory.

## Kiosk readiness discovery

Run `./Test-CyberKioskReadiness.ps1` in PowerShell on each proposed customer PC.
It writes a JSON report covering Windows edition support, UAC, console/RDP context,
local administrator recovery membership count, Shell Launcher optional-feature/provider
availability, Assigned Access command availability, current shell metadata, and the Agent
service. The report deliberately omits local account names.

The discovery script is read-only: it does not enable/disable optional features,
alter registry or Winlogon, create accounts, change shells, configure Assigned Access
or Shell Launcher, or disable hotkeys.

### Reversible Shell Launcher pilot (Enterprise / Education / IoT Enterprise only)

Install-Manager.ps1 now installs the customer Launcher under
$env:ProgramFiles\GameDesk Cyber\Launcher\GameDesk.Cyber.Launcher.exe and gives the
standard Users group read/execute access only.

Shell Launcher is optional and is not enabled by default. On a supported edition, an
administrator may enable the required Windows features during a maintenance window:

    Enable-WindowsOptionalFeature -Online -FeatureName Client-DeviceLockdown,Client-EmbeddedShellLauncher -All -NoRestart
    Restart-Computer

After Windows restarts, create a dedicated standard local customer account and verify
that a separate named recovery administrator can sign in physically. Run the read-only
readiness report, then preview the per-user shell change:

    ./Set-CyberKioskShell.ps1 -KioskUserName "GameDeskKiosk" -RecoveryAdminUserName "ShopAdmin" -LauncherPath "$env:ProgramFiles\GameDesk Cyber\Launcher\GameDesk.Cyber.Launcher.exe" -WhatIf

Only after checking the target account, recovery login, and protected Launcher path
should an administrator run the same command without -WhatIf. The tool saves the
previous per-user shell configuration, default shell, and Shell Launcher enabled state
under %ProgramData%\GameDesk\Cyber\Kiosk, with access restricted to LocalSystem and
local Administrators. It assigns GameDesk Launcher only to the named standard account
and leaves the named recovery administrator on Explorer. Changes take effect at the
next sign-in.

To restore the saved configuration, use the exact state path printed by the setup
command:

    ./Restore-CyberKioskShell.ps1 -StatePath "$env:ProgramData\GameDesk\Cyber\Kiosk\<state-file>.json"

The restore tool restores the previous kiosk-user entry, recovery-admin entry, default
shell, and Shell Launcher enabled state when no other shell entries depend on it.
Optional Windows features are intentionally left installed.

This is only a reversible shell-selection pilot, not a complete kiosk lockdown.
Shell Launcher replaces the initial shell but does not prevent access to other desktop
apps or system components. These scripts do not configure AppLocker, WDAC, GPO, disable
hotkeys, or prevent process launch through other Windows entry points. Do not use this
with customers until an application allow-list, emergency recovery, physical-console
sign-in, shell exit/restart, Agent reconnect, and game launch/exit have been validated on
the exact Windows edition. See Microsoft's [Shell Launcher configuration](https://learn.microsoft.com/en-us/windows/configuration/shell-launcher/configure),
[WESL_UserSetting](https://learn.microsoft.com/en-us/windows/configuration/shell-launcher/wesl-usersetting),
and [Assigned Access overview](https://learn.microsoft.com/en-us/windows/configuration/assigned-access/overview).

## Important limitations
- This package is for single-PC local evaluation. The server binds to 127.0.0.1:5180 by default.
- LAN pilot mode is HTTPS-only and requires importing the server's self-signed certificate on each Manager/Agent PC. Do not expose the demo listener or remote HTTP.
- Configure-Agent-Demo.ps1 runs a foreground same-PC demo. Install-Agent-Service.ps1 is the LAN pilot path: it installs the background Agent service and the customer Launcher with a per-user watchdog that restarts the UI if its process exits.
- Wine is not a supported test environment for WPF, Windows DPAPI, or Windows Service behavior. Use a real Windows 10/11 x64 machine for UI and Agent verification.
- No real games, customer data, payment data, or production credentials should be used.
- The current 50-PC check is a simulated API test, not proof of 50 physical PCs under load.
- Back up the extracted folder before experimenting. The PowerShell service-install kit is not a signed MSI, migration installer, automatic updater, or production rollout package.

## Disposable customer-session isolation and recovery

On an isolated Windows 10/11 x64 test PC, run elevated PowerShell 7 for the OS-level
profile deletion probe:

```powershell
./Test-CyberDisposableProfileCleanup.ps1
```

The probe creates one uniquely named standard local account, loads its real Windows
profile, writes synthetic marker data under that profile, unloads it, deletes the exact
SID through the Windows profile provider, and verifies that both the profile registration
and directory are gone before deleting the account.

Cyber CI also runs a Windows Agent integration test. It starts a real process with the
disposable account token on an interactive desktop, checks that the token is not an
administrator, writes markers under AppData/Temp/HKCU, verifies the account cannot modify
the protected game-install directory, and then checks that session teardown removes the
profile, hive, and account while leaving the game installation unchanged.

The Agent writes a durable customer-profile journal before creating each temporary
account. It stores device/session IDs, account name, account SID, logon SID, exact profile
path, interactive session ID, lifecycle state, and timestamps, never passwords, tokens,
or customer content. Its directory and file ACLs are restricted to LocalSystem and local
Administrators. Journal updates use flushed temporary files and atomic replacement.
Startup recovery reads only journal entries, validates the live account marker and SID,
checks the exact registered profile path and Windows loaded/reference state, and leaves
ambiguous or reparse-point paths untouched. Unjournaled Windows accounts are never
removed. If journal state is corrupt or unresolved, the local Launcher pipe blocks new
game launches. The protected journal and journal-driven recovery passed Windows Cyber CI on commit `8493bfff01eca731de827024fd2893da04bc8c10` (2026-12-18), including the real LocalSystem disposable-session lifecycle test and the separate Windows profile cleanup probe.

These automated tests run on Windows CI, but they are not a substitute for acceptance
testing on the actual Windows 10/11 PCs and game titles used by a shop. The guarantee
covers data stored in the disposable Windows user profile and its user registry hive;
it does not promise deletion of machine-wide data that a game deliberately writes under
shared ProgramData locations, protected installation directories, external launchers,
cloud accounts, or other system-wide locations. Do not use the pilot with real customer
data or treat it as production-approved until those game-specific paths and recovery
behavior have been validated on the target PCs.
