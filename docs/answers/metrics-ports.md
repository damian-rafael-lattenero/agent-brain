# Ports for the brain and daemon metrics endpoints

**Canonical answer for:** `metrics-brain-daemon-ports` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `docs/answers/metrics-inventory.md`, which keeps the full metrics inventory.

## Question

Which ports expose the brain and daemon metrics endpoints?

## Answer

- **Brain:** `http://127.0.0.1:8765/metrics` — port **8765**.
- **Daemon:** `http://127.0.0.1:9102/metrics` — port **9102**.

Both endpoints are Prometheus text surfaces bound to loopback. Prometheus scrapes both targets; Grafana reads the same data. Nothing is exposed on `0.0.0.0`.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/http/Metrics.kt`.
- `docs/observability.md` (scrape topology).
- `ops/grafana/dashboards/agent-brain.json` (both targets).
