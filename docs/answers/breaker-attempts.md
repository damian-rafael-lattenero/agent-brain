# An open breaker must not burn attempts without calling the provider

**Canonical answer for:** `breaker-burns-attempts` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05 against the worker code.
**Supersedes for this answer:** the incident comments in `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt`. The source file stays untouched.

## Question

Does an open breaker burn attempts without calling the provider?

## Answer

Not any more. An open **breaker** rejection is the provider's self-healing state, not progress on the turn, so the turn is deferred and its **attempt** counter stays untouched. The turn is retried on a later cycle; it is not marched toward gave-up while no model call is happening.

## Details

- The rejection is classified as `ExtractionFailure.ProviderDown` with `fromOpenBreaker = true`, and the worker only calls `bumpAttempts` when that flag is false. Real provider outages still count attempts and can eventually give up; a breaker-open fast failure does not.
- This is the measured 16/11 incident: before the fix, one open breaker let 13 queued turns burn their attempt counters from 0 to 5 through bump-attempts-per-cycle, all without a single model call. The `fromOpenBreaker` distinction exists to make that impossible.
- The old batch-wide `break` on `CircuitBreakerOpenException` is gone too. An open breaker is treated as a fast provider failure value, not as an exception steering the loop.
- The queue-attempts rule is therefore two-sided: pending turns are retried with a real attempt counted on genuine provider failures, while breaker-open rejections defer without consuming the turn's budget.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt`: `ProviderDown.attempts`, `fromOpenBreaker`, the comment "the defer must NOT touch the attempt counter", and the `if (!it.fromOpenBreaker) store.bumpAttempts(...)` guard.
- The same file records the 16/11 measurement: 13 queued turns burned 0 to 5 on an open breaker before the fix.
