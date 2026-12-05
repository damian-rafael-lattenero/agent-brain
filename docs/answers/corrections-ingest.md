# How the owner's corrections reach the brain

**Canonical answer for:** `corrections-bus-kind` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05 against code and the live database.
**Supersedes for this answer:** the table comment in `core/src/main/resources/migrations/0010_corrections.sql`. The migration stays untouched.

## Question

How do the owner's corrections reach the brain?

## Answer

As bus events with **kind='correction'**. The correction is appended to the same append-only JSONL bus file as everything else, the consumer ingests it, and in the same transaction the brain writes the durable row into the `corrections` table, keyed by the bus event id.

## Details

- Path: producer appends a `kind='correction'` event to `~/.zcode/agent-brain/bus-events.jsonl`; the file or kafka transport delivers it; `PgBusIngest` handles it.
- One transaction, two writes: the `bus_events` row and, when `event.kind == BusKind.CORRECTION`, the `corrections` mirror row. The mirror's id IS the bus event id, inserted insert-or-ignore, so a replay never duplicates a correction.
- The payload's meaning is a closed taxonomy: `steer` (adjust course), `stop` (end this line of work), `cancel` (undo the request) and `explicit` (the owner stated a rule). Parsing is typo-tolerant: an unknown or missing kind degrades to `explicit`, never a failed decode.
- The corrections table is the durable mirror the extractor works on and the owner decides over; it is not a second ingestion channel.
- This is the textbook idempotent consumer: at-least-once delivery outside, a primary-key dedup on the event id inside, so processing the same event twice has the effect of once.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/bus/PgBusIngest.kt`: the same transaction lands the `kind=correction` mirror row, idempotent by event id.
- `core/src/main/kotlin/dev/lattenero/brain/bus/CorrectionEvent.kt`: steer/stop/cancel/explicit and the total parser.
- `core/src/main/resources/migrations/0010_corrections.sql`: the row id is the bus event id and the consumer deduplicates by id.
- Live database, 2026-12-05: the `corrections` table holds 16 rows.
