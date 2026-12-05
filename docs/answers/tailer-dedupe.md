# What the database does with an event id it already has

**Canonical answer for:** `tailer-dedupe-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the dedup comments in `core/src/main/kotlin/dev/lattenero/brain/bus/FileTailer.kt` and the mirror tables in the book chapter `docs/book/A2.md`. Both stay on disk.

## Question

What does the database do with an event id it already has?

## Answer

It **deduplicates** by id: the insert is `INSERT ... ON CONFLICT DO NOTHING`, so a replayed event id is ignored and lands exactly once. No duplicate row, no error, no second effect.

## Details

- `bus_events.id` is the primary key of the ingest table, so the primary key itself is the dedup key.
- The corrections mirror (`migrations/0010_corrections.sql`) uses the same rule: the row id IS the bus event id, and the migration states that an at-least-once replay lands once because the consumer deduplicates by id.
- This is what makes at-least-once delivery safe on both the file and the kafka transport: a crash between insert and mark simply re-runs the turn and the replay is absorbed.
- Deduplication by id is different from memory dedup by embedding similarity. One is exact identity of an event, the other is a similarity judgment over text.

## Evidence

- `docs/adr/ADR-003-kafka-is-a-bridge.md` (`INSERT ... ON CONFLICT DO NOTHING` on `bus_events.id`).
- `core/src/main/resources/migrations/0010_corrections.sql` (the corrections mirror deduplicates by event id).
