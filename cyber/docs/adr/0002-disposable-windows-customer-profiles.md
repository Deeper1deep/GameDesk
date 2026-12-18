# ADR 0002 — Disposable Windows customer profiles

- **Status:** Durable profile lifecycle journal implemented; new Windows CI validation and physical acceptance remain
- **Date:** 2026-12-17
- **Scope:** Windows Cyber client PCs
- **Supersedes:** The assumption that a per-device workspace is sufficient to erase customer data

## Context

The original GameDesk workspace cleanup was not sufficient to remove customer-specific Windows profile data. The Agent provisions a unique local standard account/profile for each paid session, loads the profile, and launches the approved game under that user's token in the active interactive Windows session. The process is created suspended, assigned to an Agent-owned kill-on-close Job Object, and resumed only after successful containment.

On expiry or cleanup, the Agent stops the contained process tree before unloading and deleting the profile, then removes the temporary local account after profile deletion is verified. The separate GameDesk ProgramData workspace remains supplemental cleanup. A protected journal is written before account creation and updated across account creation, profile load, active use, unload, profile deletion, and account removal. It stores only device/session IDs, account name, account/logon SIDs, exact profile path, interactive session ID, lifecycle state, and timestamps; it never stores passwords, tokens, or customer content. Directory and file ACLs are restricted to LocalSystem and local Administrators, and writes are flushed and atomically replaced.

Startup recovery uses only journaled entries, validates the account marker and SID, checks the exact registered Windows profile path and loaded/reference status, and refuses ambiguous or reparse-point paths. The Launcher pipe blocks game launches while any previous journal entry remains unresolved or the journal is corrupt. This new journal implementation is awaiting its own Windows CI validation. The earlier disposable-account/profile lifecycle test passed on commit `407438da09e3fe867779e07bbbc1e07bcedc8cbd` on 2026-12-17, but that result does not validate the new journal code or replace physical acceptance.

Games may still write data outside their user profile into machine-wide/shared locations. The project must not claim universal customer-data deletion until those game-specific paths are assessed and physical acceptance is complete.

## Decision

### 1. Run every customer game under a disposable local standard account

The Agent will provision a uniquely named, non-administrator local account for each paid customer session. The account name will use a reserved GameDesk prefix plus a cryptographically random suffix. Its password will be generated randomly, held only in protected process memory for the lifetime of provisioning, and never written to appsettings, logs, command output, the database, or a plaintext file.

The account will:
- be a member of the standard Users group only;
- not be a member of Administrators, Remote Desktop Users, or other privileged groups;
- have no reusable customer password or credential;
- be associated with exactly one local session ID and device ID in a service-protected cleanup journal;
- have no ability to modify installed GameDesk binaries, shared game installation directories, or Windows system directories.

A new profile/account is created for each paid session rather than reusing the previous customer's profile. No customer profile is reused after expiry.

### 2. The Agent, not the Launcher, owns process launch and cleanup

The Launcher remains the interactive customer-facing UI. It may request a launch for an approved GameId, but it must not create the game process itself.

The Agent will validate the server-issued launch grant, create/load the disposable user's profile, build that user's environment block, and launch the approved executable in the active console session under that user's token. The process will be created suspended, assigned to a Job Object with `KILL_ON_JOB_CLOSE`, and resumed only after successful assignment. The Job Object remains owned by the Agent so closing the Launcher cannot orphan a game or bypass cleanup.

For an interactive process, the implementation must use the correct interactive window station/desktop and narrowly grant the disposable user's SID access to the required window station/desktop objects. It must not grant broad access to all interactive users. It must verify the intended active console session and must fail closed when the console session/token setup is ambiguous or unsupported.

The existing suspended-create → assign-to-job → resume ordering is mandatory and must be preserved in the Agent implementation.

### 3. Expiry cleanup is an ordered, verified lifecycle

On authoritative session expiry, cancellation, revocation, or loss of launch authorization, the Agent must perform these steps in order:

1. Mark the session as closing and reject every new game launch for that session.
2. Close the session Job Object and wait for all processes in the job, including descendants and helper processes, to exit.
3. Close process, token, registry, and profile handles owned by GameDesk.
4. Unload the disposable user's profile. If Windows reports that the profile is still in use, cleanup remains pending and the account must not be reused.
5. Delete the profile by its recorded SID using the Windows User Profile API, and verify that the profile is no longer registered/loaded.
6. Delete the corresponding local account only after the profile deletion succeeds.
7. Remove the service-protected cleanup journal entry only after successful verification. Otherwise retain a non-secret pending-cleanup record, block another customer launch, and expose a clear staff-visible cleanup error.

The service must not report cleanup success just because the GameDesk workspace is empty. A failure at any stage must be visible and retried safely; it must never trigger a broad recursive delete.

### 4. Crash recovery and ownership

The Agent keeps a durable, ACL-protected journal under a GameDesk-owned ProgramData location. It stores only device/session IDs, the reserved account name, account SID, logon SID, exact profile path, interactive session ID, lifecycle state, and timestamps. It never stores the generated password, access tokens, or customer content. The journal directory and file DACLs are restricted to LocalSystem and local Administrators. Updates are written to a temporary file with write-through and an explicit disk flush, then atomically replace the prior journal.

On startup, the Agent reconciles only identities present in the journal. For an existing account it verifies the reserved GameDesk account marker and local SID; it checks the exact profile path against Windows' ProfileList registration, rejects reparse points, and refuses profiles that are still loaded or referenced. Unjournaled accounts are never deleted. A corrupt or inaccessible journal, or an entry that cannot be resolved safely, keeps the Launcher pipe closed to new game launches until recovery succeeds.

### 5. Shared and game-install data are handled explicitly

Game installations remain machine-wide and read-only to customer accounts wherever possible. The profile deletion must never target:
- Program Files or Program Files (x86) game installation directories;
- GameDesk Server, Manager, Agent, or Launcher binaries;
- owner/staff Windows profiles;
- shared shop documents or common business data;
- the server database, transaction history, or audit trail.

Some games write saves, crash dumps, or caches beside their installation or to shared ProgramData/Public locations. Those paths cannot be safely inferred or recursively erased. Each game must have a reviewed per-game data policy that either redirects its writable data into the disposable profile/workspace or explicitly identifies a dedicated GameDesk-owned session directory that can be safely removed. A game that requires unsafe shared writes is not eligible for enforced privacy mode until that policy exists.

### 6. Fail closed and report limits honestly

Production privacy mode is **Enforced**: if the Agent cannot create the disposable account/profile, create the correct user token, start the process in the expected interactive session, contain its process tree, or complete the required cleanup, it must deny game launch and alert staff.

The existing per-device ProgramData workspace remains an additional staging/cache location, not the privacy boundary.

This design provides logical removal of the disposable local Windows profile and its user settings. It does not claim forensic secure erasure of SSD blocks, removal of cloud-synced data, deletion of data intentionally saved to external/shared locations, or removal of server-side billing/audit records. Those are separate retention and storage policies.

### 7. Kiosk lockdown is a separate layer

Disposable profiles provide per-customer data separation; they do not by themselves prevent a customer from opening Explorer, Settings, Task Manager, command shells, or other installed applications. Kiosk/restricted-user configuration remains a separate workstream.

- Prefer Assigned Access multi-app restricted user experience where the installed Windows edition supports it.
- Use Shell Launcher only on editions that support it, with an explicit recovery route.
- Detect the actual Windows edition and supported configuration before applying policy.
- Never enable lockdown until the installer has verified an administrator recovery account, a tested removal/rollback path, and successful recovery after a simulated failed Launcher start.
- The Manager must clearly show whether the machine is merely profile-isolated or also kiosk-locked.

No kiosk policy may be applied by the session-expiry path.

## Required implementation phases

### Phase A — Profile lifecycle primitives
- Add a Windows-only profile/account lifecycle service behind an interface.
- Add safe local account creation, SID capture, profile load/unload, profile deletion, account deletion, and startup reconciliation.
- Keep credentials transient; add structured, redacted lifecycle audit events.
- Unit-test orchestration with fakes and add Windows integration tests for the native APIs.

### Phase B — Agent-owned game process broker
- Move game process creation from Launcher to Agent.
- Preserve suspended process creation and Job Object assignment before resume.
- Verify console-session routing, window-station/desktop ACLs, and pipe client authorization.
- Ensure the Agent owns termination even if Launcher exits or crashes.

### Phase C — Expiry and recovery
- Replace the fixed two-second cleanup delay with an explicit process/profile lifecycle completion signal.
- Add tests for expiry during launch, Launcher crash, Agent restart, service shutdown, locked profile files, failed profile unload, failed profile deletion, and duplicate cleanup notifications.
- Deny subsequent launch until previous-session cleanup has been verified complete.

### Phase D — Game compatibility and privacy acceptance
- Test representative games and their platform launchers under a standard disposable profile.
- Verify expected save/cache behavior and per-game writable paths.
- Confirm a second customer cannot see the first customer's profile files, registry data, browser state, or GameDesk session workspace.
- Confirm game installation files, shop-owner data, shared business data, and billing/audit history remain intact.
- Test on real supported Windows editions and physical client hardware.

### Phase E — Kiosk and production readiness
- Implement edition-aware Assigned Access/Shell Launcher setup only after Phases A–D pass.
- Provide an administrator recovery account, rollback/uninstall workflow, signed installer, and documented support procedure.
- Run a physical multi-PC acceptance test before any production release.

## Acceptance criteria

The feature is not complete until Windows integration tests and physical tests demonstrate all of the following:

- A customer game process runs with a disposable standard-user SID different from the shop/owner account and Agent service account.
- The game process receives a real per-customer Windows profile and user environment.
- Every process in the game's Job Object is gone before profile unload/deletion begins.
- The old user's profile and per-user registry/settings are no longer registered after cleanup.
- A new customer receives a different account SID/profile and cannot read prior customer data.
- A cleanup failure is visible, leaves a recoverable journal entry, and blocks a new launch.
- Game installation directories and owner/staff/business data are unchanged.
- The service never deletes arbitrary profile paths or non-GameDesk accounts.
- The expiry path does not depend on an arbitrary sleep or a Launcher polling interval.

## Implementation status — December 18, 2026

### Implemented and covered by Windows CI

- Disposable local standard account/profile provisioning for a paid session.
- Loading the disposable profile and creating the approved game process under its token.
- Suspended process creation, Agent-owned kill-on-close Job Object assignment, then process resume.
- Session teardown that terminates the contained process tree before profile unload/deletion and account removal.
- Startup recovery driven exclusively by the protected journal, with account-marker/SID/path/loaded-state checks and a local launch gate for unresolved entries.
- Failure reporting and server-side cleanup-pending behavior that blocks a new session until cleanup is resolved.

The previous Windows CI run passed on 2026-12-17 before the journal integration. The latest journal code requires its own successful Windows CI run. Neither result establishes physical game compatibility or support for every Windows edition.

### Still required

- Add failure-injection tests for corrupt journal content, ACL tampering, interrupted atomic replacement, and interruptions at each account/profile cleanup transition.
- Add and verify the remaining failure-path tests: interrupted provisioning, expiry during launch, locked files, failed unload, failed deletion, service shutdown/restart, and duplicate cleanup events.
- Review each supported game/launcher for machine-wide and shared writable paths; exclude titles whose data cannot be safely isolated.
- Complete real Windows PC acceptance, including a second-customer privacy check.
- Implement kiosk lockdown only as a separate phase, with edition detection, administrator recovery, and tested rollback.

The logical deletion guarantee applies to the disposable local user profile and its user registry hive. It does not promise forensic secure erasure, deletion of cloud data, or cleanup of data intentionally written outside the disposable profile.

## Windows API and platform references

- [CreateProcessAsUserW](https://learn.microsoft.com/en-us/windows/win32/api/processthreadsapi/nf-processthreadsapi-createprocessasuserw)
- [LoadUserProfileW](https://learn.microsoft.com/en-us/windows/win32/api/userenv/nf-userenv-loaduserprofilew)
- [DeleteProfileW](https://learn.microsoft.com/en-us/windows/win32/api/userenv/nf-userenv-deleteprofilew)
- [User Profiles Reference](https://learn.microsoft.com/en-us/windows/win32/shell/user-profiles-reference)
- [Windows interactive services guidance](https://learn.microsoft.com/en-us/windows/desktop/Services/interactive-services)
- [Assigned Access overview and supported editions](https://learn.microsoft.com/en-us/windows/configuration/kiosk-single-app)
- [Shell Launcher overview and supported editions](https://learn.microsoft.com/en-us/windows/configuration/kiosk-shelllauncher)


## Per-game privacy review procedure

Use [GAME_DATA_PRIVACY_REVIEW.md](../GAME_DATA_PRIVACY_REVIEW.md) for every game build and PC installation before marking its customer-data isolation review as verified. The checklist requires an exact writable-data inventory, disposable-account and second-customer tests, session-expiry cleanup verification, and confirmation that shared business data and game binaries remain intact. The existing server review flag is an operator attestation; it is not automatic runtime monitoring of file or registry writes. A title with unresolved shared writes must remain blocked from privacy-enforced sessions.
