# Which advisory lock id the migration runner takes

**Canonical answer for:** `migrator-lock-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

Which advisory lock id does the migration runner take?

## Answer

PostgreSQL advisory lock **727001**. The constant is `Config.MIGRATION_LOCK_ID = 727001L`; `Migrator` calls `pg_advisory_lock(727001)` before reading and applying migrations, so concurrent migrators serialize on that id.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/db/Migrator.kt`.
- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt` (`MIGRATION_LOCK_ID`).
- `docs/adr/0007-sqldelight-typed-migration.md`.
