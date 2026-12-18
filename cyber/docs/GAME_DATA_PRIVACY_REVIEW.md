# Per-game customer-data privacy review

**Purpose:** decide whether one exact game build and launcher configuration may run in GameDesk Cyber's disposable customer profile.

A checked review is a recorded test, not a promise that every game is automatically private. Do not mark a title verified from its name or publisher alone. Review each PC installation and repeat the review after any executable, working-directory, argument, launcher, game-version, or platform change.

## 1. Exact build under review

- Game name:
- Game ID:
- PC / device ID:
- Installed version and build:
- Executable full path:
- Working directory:
- Launch arguments (redact secrets; ideally none):
- Game launcher / platform:
- Review date (UTC):
- Reviewer:

## 2. Writable-data inventory

For each location, record the exact observed path, whether the game writes there, and the test used. Use 'Not observed' only after testing; use 'Not applicable' with a reason when appropriate.

| Data location | Exact observed path(s) | Writes observed? | Evidence / test |
|---|---|---|---|
| User profile / Documents / Saved Games | | | |
| Roaming AppData | | | |
| Local AppData / Temp / shader cache | | | |
| HKCU registry | | | |
| Game installation directory | | | |
| ProgramData (machine-wide) | | | |
| Public / shared user folders | | | |
| Other local drives / custom paths | | | |
| Cloud sync / account-based saves | | | |
| Launcher / platform cache and credentials | | | |
| Crash dumps / logs / telemetry | | | |

Never include customer passwords, tokens, personal files, or actual save contents in this review. Paths and redacted evidence are enough.

## 3. Required isolation tests

- [ ] Launch the game using a disposable standard Windows account, not the shop owner, Manager, or Agent identity.
- [ ] Confirm the process token SID equals the disposable account SID.
- [ ] Confirm writes to per-user profile, AppData, Temp, and HKCU remain under that disposable profile.
- [ ] Search for writes outside the profile, especially ProgramData, Public, install root, other drives, and shared launcher directories.
- [ ] End the paid session and verify the game process tree exits before profile unload.
- [ ] Verify Windows no longer registers the disposable profile and the exact profile directory is gone.
- [ ] Start a second disposable customer account and verify it cannot read the previous customer's files, registry hive, launcher state, or credentials.
- [ ] Confirm shared game binaries remain installed and readable/executable by standard users but are not writable by them.
- [ ] Confirm owner/staff profiles, shop documents, GameDesk database, invoices, audit history, and shared business data remain intact.
- [ ] Repeat after a game update and after a launcher update.

## 4. Findings and decision

- Confirmed per-user save paths:
- Confirmed per-user cache paths:
- Confirmed shared or machine-wide writes:
- Cloud/account data that GameDesk cannot erase:
- Mitigation / redirection / dedicated cleanup policy:
- Remaining uncertainty:

**Decision:** `Approved` / `Blocked` / `Needs physical test`

Only choose **Approved** when all required tests pass and every shared write has a reviewed, safe handling policy. A title with unredirected customer writes to shared or machine-wide locations remains blocked from privacy-enforced sessions.

## 5. Manager review note

When saving the installation in Manager, put a concise, redacted summary of the exact version, observed save/cache locations, shared-write findings, second-account test, and cleanup test in the existing customer-data review notes. The server currently treats that review as operator attestation and revokes it when launch configuration changes or a new game build is successfully deployed; it does not independently inspect the game process's file and registry writes.

## 6. Scope limitations

Disposable Windows profile deletion removes that local profile and its per-user registry hive after successful unload. It is not forensic SSD erasure and does not delete cloud saves, online account data, remote launcher records, external-drive data, or data deliberately written to unreviewed shared locations. Do not advertise those outcomes as guaranteed.
