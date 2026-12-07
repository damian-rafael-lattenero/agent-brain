# What a KAP Progress report carries

**Canonical answer for:** `kap-progress-drain-poll` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `kap-stream/src/commonMain/kotlin/kap/Progress.kt`.

## Question

What two facts does a KAP `Progress` report carry about one drain poll?

## Answer

A `Progress` report carries two facts:

- `total`: how many items **this poll** handed over, non-negative. The drain's grand total is the sum of the emitted reports' totals, not a running counter inside the report.
- `quiet`: whether the source reported nothing left to drain. A quiet report is never emitted by `pollUntilQuiet` because it carries nothing to emit; `Schedule.debounce` counts consecutive quiet reports to end the drain.

## Evidence

- `kap-stream/src/commonMain/kotlin/kap/Progress.kt`.
