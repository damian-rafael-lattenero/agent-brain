# How the file transport tracks its position in the bus file

**Canonical answer for:** `tailer-byte-offset` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05 against code and web research.
**Supersedes for this answer:** the transport line in `docs/adr/ADR-003-kafka-is-a-bridge.md`. The ADR stays on disk.

## Question

How does the file transport track its position in the bus file?

## Answer

With a persisted **byte offset**. The tailer remembers how many bytes of `bus-events.jsonl` it has already consumed, stores that offset in `bus-offset.json` under the brain's state directory, and resumes from it after a restart. If the file shrinks, it treats that as truncation or rotation and starts again from zero.

## Details

- `OffsetStore` keeps one small JSON document, `{"offset": n}`, and every save is atomic: write a temp file, then move it over the old one. A crash cannot leave a half-written offset.
- On load, a missing offset file means offset 0; an unreadable one is logged and also starts from 0, which replays the file rather than skipping events. Database idempotency by event id makes that replay safe.
- Shrink detection is the rotation story: when the current file size drops below the stored offset, the tail restarts from zero and the `shrinks` counter increments.
- The position is observable: `brain_bus_offset_bytes` and `brain_bus_lag_bytes` (file bytes minus offset) are exported on `/metrics`.
- The Kafka bridge keeps its own independent cursor in `bus-offset-bridge.json`, so bridging never disturbs the brain's own offset.
- This matches durable tailer practice: a cursor must survive restarts, be written atomically, and handle rotation explicitly instead of assuming the file only ever grows.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/bus/FileTailer.kt`: `OffsetStore` (atomic temp-file-plus-move save), `stateDir.resolve("bus-offset.json")`, and the shrink path.
- `core/src/main/kotlin/dev/lattenero/brain/bus/Kafka.kt`: the bridge's separate `bus-offset-bridge.json`.
- `core/src/main/kotlin/dev/lattenero/brain/http/MetricsInventory.kt`: offset and lag metrics.
- Web research on resumable log ingestion: durable cursors, atomic persistence and explicit truncation/rotation handling are the standard requirements.
