# Which transports carry bus events into the brain

**Canonical answer for:** `bus-transport-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** `docs/adr/ADR-003-kafka-is-a-bridge.md`, which stays on disk as the architectural decision record.

## Question

Which transports can carry bus events into the brain?

## Answer

Two: the **file** transport and the **kafka** transport, selected by `bus_transport: file | kafka`. Both feed one handler, and the source of truth is an append-only JSONL **file**, `~/.zcode/agent-brain/bus-events.jsonl`.

## Details

- Producers (the Telegram bot, the coding harness) only append a JSON line to the file. Neither carries a Kafka client.
- The file transport tails that file by byte offset, with shrink detection for truncation or rotation.
- The kafka transport is fed by a separate bridge process that tails the same file and produces to a topic keyed by session id (Redpanda in compose). Kafka is a bridge, not the spine.
- Idempotency lives in the database: `bus_events.id` is the primary key and ingest is `INSERT ... ON CONFLICT DO NOTHING`, so at-least-once delivery is safe on either transport.
- Global ordering is not guaranteed; per-session ordering is preserved by the key. A contract test feeds identical fixtures through both transports and asserts identical database state.

## Evidence

- `docs/adr/ADR-003-kafka-is-a-bridge.md`.
- `core/src/main/kotlin/dev/lattenero/brain/bus/` (tailer and transport abstraction).
