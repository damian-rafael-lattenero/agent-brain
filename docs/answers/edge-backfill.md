# What the memory edge backfill builds and why replay is idempotent

**Canonical answer for:** `edge-backfill-idempotent` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `core/src/main/kotlin/dev/lattenero/brain/memory/EdgeBackfill.kt` and `HANDOFF.md`.

## Question

Which graph edges does the one-shot memory backfill build, and how does it avoid duplicates on replay?

## Answer

The backfill builds all three edge kinds:

- **related**: neighbors inside the 0.70–0.90 similarity band, capped per source row;
- **cooccur**: memories that appeared together in one turn, one edge per unordered pair;
- **temporal**: consecutive alive memories in the same session within the 600-second window.

Every insert is `INSERT ... ON CONFLICT DO NOTHING` against the unique `(src_id, dst_id, kind)` key. A second run therefore inserts zero new rows. Forgotten rows are excluded on both ends through the shared `ALIVE_CTE`, and the related scan paginates by id because the vector leg is the expensive one.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/EdgeBackfill.kt`.
- `core/src/main/resources/migrations/0005_memory_edges.sql`.
