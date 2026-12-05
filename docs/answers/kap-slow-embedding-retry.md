# What broke the retry of a slow embedding call

**Canonical answer for:** `kap-slow-embedding-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the relevant sections of `kap/docs/modules/kap-resilience.md`, which stays on disk as the full module documentation.

## Question

What broke the retry of a slow embedding call?

## Answer

**Cancellation**, not the retry policy. A plain `withTimeout` around a slow embedding call cancels the coroutine, and a `CancellationException` is control flow rather than an ordinary failure. The retry schedule only sees ordinary failures, so it never got a failure to retry: the whole call aborted instead of being retried.

## Details

- A retry schedule decides Continue/Stop from the error value it is handed. Cancellation never reaches it as such a value, because structured concurrency treats cancellation as the end of the coroutine, not as a retryable error.
- The kap fix is `timeoutAsFailure`: it converts the **timeout** into an ordinary failure value, which makes the slow call composable with `retry(...)`, `withCircuitBreaker(...)` and `recover { }`.
- Composition order matters: turn the timeout into a failure first, then apply the schedule. The module's full composition is exactly `timeoutAsFailure(...)` followed by the breaker and the retry schedule.

## Evidence

- `kap/docs/modules/kap-resilience.md`: the full composition uses `timeoutAsFailure(500.milliseconds)` before `retry(Schedule...)`; the raw-coroutines examples rethrow `CancellationException` instead of retrying it.
