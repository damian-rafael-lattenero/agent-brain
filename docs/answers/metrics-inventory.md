# Where the bus lag and duplicate counters are exposed

**Canonical answer for:** `metrics-inventory-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the metrics surface description in `docs/observability.md`, which stays on disk as the full observability runbook.

## Question

Where are the bus lag and duplicate counters exposed?

## Answer

As **Prometheus** metrics on the brain's **`/metrics`** endpoint, `GET http://127.0.0.1:8765/metrics`:

- `brain_bus_lag_bytes` (gauge): bytes the tailer has not consumed, file size minus offset.
- `brain_bus_events_duplicates_total` (counter): accepted events the database already had, ignored.

## Details

- The brain's `/metrics` is a pure projection of the snapshots `/bus/status`, `/rag/stats` and `/memory/status` already serve as JSON. `BusStatus.lagBytes` and `BusStatus.duplicates` are the sources of the two bus numbers.
- The daemon exposes its own second surface at `GET http://127.0.0.1:9102/metrics` (turn, bus, memory and zconn families).
- Prometheus in the compose stack scrapes both targets, and Grafana at `http://127.0.0.1:3000` reads the same data. Everything binds to loopback; nothing is exposed on `0.0.0.0`.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/http/MetricsInventory.kt` (`brain_bus_lag_bytes`, `brain_bus_events_duplicates_total`).
- `core/src/main/kotlin/dev/lattenero/brain/http/Metrics.kt` (projection from `BusStatus`).
- `docs/observability.md` (scrape topology).
