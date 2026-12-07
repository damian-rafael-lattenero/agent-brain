# The quota watcher knobs

**Canonical answer for:** `quota-watch-knob` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/QuotaWatchKnob.kt`.

## Question

Which knobs control the quota watcher, and what happens when one has a bad value?

## Answer

Three keys in `daemon.json`, read once at boot:

- `quota_watch` (boolean, **default ON**) enables the periodic quota pass;
- `quota_alert_pct` (integer, **default 10**) is the remaining-percent alert line;
- `quota_watch_min` (integer, **default 30**) is the pass cadence in minutes.

A bad value **never throws**: it degrades to its default loudly, and the warning lands in the daemon log.

## Evidence

- `modules/daemon/src/main/kotlin/dev/lattenero/bot/daemon/QuotaWatchKnob.kt`.
