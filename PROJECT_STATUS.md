# GameDesk - security hardening and quick login (branch `feature/security-hardening-quick-login`)

Last verified: GitHub CI run 50196074808 on commit db06c7b - unit tests, lint, debug build and the
unsigned release build check all succeeded. Nothing was published, merged to main, or uploaded.

## Done (all covered by tests that ran in CI)
- Backup format v6 includes `day_openings`; restore replaces them; older files still import.
- Permissions: station/pricing/supplier gates in repositories; manager default = allowed, cashier = denied.
- Employee sign-in: persistent progressive lockout (4 free attempts, then 30s..15m); unknown phones throttled alike.
- Update verification: size, SHA-256, package, versionCode, signer vs installed cert, before the installer.
- Opening float of a closed day cannot change until the day is reopened; changes audited with the old value.
- Product audit: add / edit / price / stock config / hide / restore, with before and after.
- Smart session + quick PIN: Keystore-encrypted session record, per-employee salted PIN (4-6 digits),
  lock timeout (immediately / 1 / 5 default / 15 / 30), reboot locks, switch user, audit events.
  No Room schema change.
- Printing honours page ranges (code is in CI-built APK; printing itself needs a device check).
- Release workflow: fails safe on unreadable metadata; logic tested locally with Python only
  (the workflow itself has never been run).

## Not verified
- Nothing ran on a real device: lock screen UI, Keystore on hardware, printing, installer flow.
- release.yml changes are unexecuted on GitHub.

## Next step
Owner reviews the branch / PR, tests the APK on a device, then decides on merge and release.
