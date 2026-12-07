# The bus contract: ordering and ingest counters

**Canonical answer for:** `bus-per-session-ordering` and `bus-ingest-counters` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for these answers:** `docs/adr/ADR-003-kafka-is-a-bridge.md`, `docs/answers/bus-transports.md` and `core/src/main/kotlin/dev/lattenero/brain/bus/PgBusIngest.kt`.

## What ordering the bus guarantees

Global ordering is **not** guaranteed; **per-session ordering** is. The Kafka bridge keys every event by session id, and the file transport preserves append order. Consumers must not depend on a global order, only on the order inside one session.

## What the ingest handler counts

The handler's business counters are:

- `seen`: events accepted by the handler;
- `inserted`: new rows written;
- `duplicates`: accepted events the database already had and ignored;
- `lastTs` and `lastKind`: the last accepted event's timestamp and kind.

These are **business counters, not liveness metrics**. Liveness is the process handle's restart count and heartbeat age. Idempotency comes from `bus_events.id` as primary key and `INSERT ... ON CONFLICT DO NOTHING`, which makes at-least-once delivery safe.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/bus/PgBusIngest.kt` (`IngestCounters`).
- `docs/adr/ADR-003-kafka-is-a-bridge.md` (ordering).
- `docs/answers/bus-transports.md` (transport and idempotency).
