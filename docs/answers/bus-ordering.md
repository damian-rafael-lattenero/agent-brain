# What ordering the bus guarantees

**Canonical answer for:** `bus-per-session-ordering` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What ordering does the bus guarantee?

## Answer

Global ordering is **not** guaranteed. **Per-session ordering** is preserved: the Kafka bridge keys every event by session id, and the file transport appends in order. Consumers may depend on the order inside one session, never on a global order across sessions.

## Evidence

- `docs/adr/ADR-003-kafka-is-a-bridge.md` (ordering contract).
- `docs/answers/bus-transports.md` (key by session and transport parity).
