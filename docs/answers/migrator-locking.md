# How migration runs are locked and serialized

**Canonical answer for:** `migrator-lock-literal` and `migrator-race-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for these answers:** `docs/adr/0007-sqldelight-typed-migration.md` and `core/src/main/kotlin/dev/lattenero/brain/db/Migrator.kt`, which remain the design record and implementation.

## Advisory lock ID

The migration runner takes PostgreSQL advisory lock **727001**. The value is `Config.MIGRATION_LOCK_ID = 727001L`.

## What serializes two migrators

`Migrator` calls `pg_advisory_lock` with that ID before reading and applying migrations. The lock is held for the migration transaction, so two processes racing to migrate serialize on the same advisory lock: the second waits until the first finishes, then sees the already-applied versions. The lock is released with the connection/session. No second migrator can apply the same migration concurrently.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/db/Migrator.kt`.
- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt` (`MIGRATION_LOCK_ID`).
- `docs/adr/0007-sqldelight-typed-migration.md`.
