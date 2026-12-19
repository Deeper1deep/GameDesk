# Phase 0 — Existing GameDesk Audit

Audit baseline: repository \`Deeper1deep/GameDesk\`, branch \`main\`, commit \`e435dbd7a01f12ef62bd89db1d2d1e8b26f526f4\`.

This is a source-level audit of the files inspected for the Cyber foundation. It is not a claim that the Android app has been rebuilt or tested in this work session.

## Confirmed existing structure

- Android application: Kotlin, Jetpack Compose, Material 3.
- Application ID and namespace: \`com.deeper.gamedesk\`.
- Room database: \`GameDeskDatabase\`, schema version 11.
- Existing standalone business modules include billing, sessions, stations, payments, sales, products, customers, suppliers, expenses, employees, reporting, daily openings/closings, backup, audit, and synchronization.
- The current repository contains unit tests for billing, sessions, permissions, backup/restore, sync protocol/crypto, database migrations, invoices, and UI logic.
- Android release signing is sourced from GitHub secrets and production releases are directed to the separate \`GameDesk-Updates\` repository.

## Reusable business rules

The existing \`billing/BillingEngine.kt\` is intentionally pure Kotlin and has no Android, database, or clock dependency. It defines:

- Money in integer minor units.
- Billable-duration rounding.
- Hourly pro-rata charging and whole-pound rounding.
- Minimum charges.
- Invoice totals and discount validation.

This is a useful behavioral reference for a .NET billing implementation. Do not assume that copying source code across languages is equivalent to parity: create cross-platform test vectors and compare exact inputs/outputs.

The existing \`SessionRepository\` uses database transactions and a compare-and-set station claim to prevent two simultaneous sessions on one station. Preserve these concurrency guarantees in the server domain.

## Existing sync limitations for Cyber use

The Android sync implementation is not a ready-made PC control server:

- \`SyncManager\` documents a primary/mirror snapshot model.
- The primary sends full snapshots; the mirror is read-only.
- Pairing and transport are implemented inside the Android app process and use Android-specific discovery/storage facilities.
- The current model does not provide the command queue, per-command acknowledgements, per-PC operational state, central live-session authority, or multi-writer conflict model required by Cyber.

Therefore, GameDesk Cyber must have an independent dedicated Windows service and a separately versioned API/protocol. Android can become an authenticated optional client of that server while retaining its current standalone mode.

The existing snapshot protocol may remain available for its current Android use case. Do not silently repurpose or break it.

## Database and compatibility boundary

Do not place the Android Room database file on a network share. Do not let Windows and Android open the same SQLite file concurrently.

The Cyber server owns connected-mode records in its own database. Android standalone data remains in the existing Room database. Any future migration or transfer must be explicit, versioned, validated, idempotent, and backed up.

Use the existing financial behavior as a compatibility specification, not as a reason to change the Android schema or replace its repositories.

## Release boundary

The Android source repository and \`GameDesk-Updates\` are separate. Cyber work must not modify the existing APK release channel, signing keys, version metadata, or published artifacts. Production publication is outside the scope of this branch.
