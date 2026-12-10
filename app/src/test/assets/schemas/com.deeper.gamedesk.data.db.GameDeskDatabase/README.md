# Test-asset Room schemas — SUPERSEDED, kept as duplicates

`MigrationTestHelper` reads its schemas from the MAIN assets
(`app/src/main/assets/schemas/...`), not from here: under Robolectric the test
source set's assets are not exposed through the instrumentation context, so
every `createDatabase` call threw FileNotFoundException. These copies are
identical to the main-asset ones and are kept only because the push path used
for this branch cannot delete files from the remote; do not edit them here —
edit `app/src/main/assets/schemas/` instead.

## Provenance

- `5.json` — copied verbatim from the Room-generated schema in
  `app/schemas/com.deeper.gamedesk.data.db.GameDeskDatabase/5.json`.
- `1.json`–`4.json` — RECONSTRUCTED, because no v1–v4 schema was ever committed.
  Each is the later schema minus the columns its migration added, derived
  mechanically from `5.json` (see `/tmp/gen_schemas.py`, kept out of the repo):
  - `4.json` = `5.json` minus `shop_settings.defaultHourlyRateMinor`,
    `shop_settings.enabledPaymentMethods` (added by `MIGRATION_4_5`).
  - `3.json` = `4.json` (same schema — `MIGRATION_3_4` is a data-only repair).
  - `2.json` = `3.json` minus `payments.tipMinor` (added by `MIGRATION_2_3`).
  - `1.json` = `2.json` minus `sessions.plannedMillis`, `sessions.autoStop`
    (added by `MIGRATION_1_2`).
  - Every file carries the v5 `identityHash` as a placeholder: Room's hash cannot be
    hand-computed, and it is inert here — Room overwrites the stored hash when a
    migration runs and validates the resulting tables column by column. What must be
    right is the table/column/index definitions, and those were verified against the
    migration SQL and against `5.json`.

These files are test fixtures. `1.json`–`6.json` are also committed in
`app/schemas/` (the Room export directory) so every migratable version has a
committed schema there; `1.json`–`4.json` there are the same reconstructed
fixtures. Never hand-edit the generated `6.json` under `app/schemas/` — the
build regenerates its identity hash.

## Adding a version

When the database version bumps to N+1: the build generates
`app/schemas/.../N+1.json`. Copy the generated `N.json` from `app/schemas/` to
`app/src/main/assets/schemas/` (it becomes the new "migrate from" fixture) and
extend `GameDeskMigrationTest` (including the drift test's expected file list).
