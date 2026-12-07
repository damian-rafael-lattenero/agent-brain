# How the memory queue decides pending turns and retry limits

**Canonical answer for:** `queue-attempts-mechanics` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt`, which remains the implementation.

## Question

How does the queue decide which turns are pending, and how many times are they retried?

## Answer

Each worker cycle calls `store.pendingTurns(batch, maxAttempts)`. A turn is **pending** when it has not been processed and its stored attempt count is below the cap. `DEFAULT_MAX_ATTEMPTS = 5`.

On a provider failure the turn is deferred, the attempt is counted, and the turn is retried on a later cycle. When the attempt count reaches the cap, the turn is quarantined with a `GaveUp` reason instead of retried forever. An open circuit breaker does **not** consume the turn's attempt budget: that failure belongs to the provider's self-healing state, so the turn stays pending at the same attempt count.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryWorker.kt` (`pendingTurns`, `DEFAULT_MAX_ATTEMPTS`, `ProviderDown`, `GaveUp`).
- `core/src/main/resources/migrations/0003_memory_pipeline.sql` (turn attempt state).
