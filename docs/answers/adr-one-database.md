# The database and extension chosen by ADR-001

**Canonical answer for:** `more-100` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What database and extension does ADR-001 choose to hold bus events, documents, chunks, memories, quarantine and eval runs?

## Answer

One **Postgres 18** database with the **pgvector** extension holds all of it. Vector search uses HNSW cosine indexes; full-text search uses generated `tsvector` columns. The collections named in the ADR — bus events, documents, chunks, memories, quarantine, eval runs — live in that single database, alongside `schema_migrations` and `brain_meta`.

## Evidence

- `docs/adr/ADR-001-one-database.md`.
