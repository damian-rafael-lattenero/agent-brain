# Default memory half-life

**Canonical answer for:** `memory-lifecycle-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

How long is a memory's half-life by default?

## Answer

**30 days.** The configuration default is `"memory_half_life_days" to 30`. The same half-life drives salience decay and the lifecycle classification; after one half-life of silence a salience-1.0 memory cools, and after three it reaches the forgetting floor.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt` (`memory_half_life_days`).
- `core/src/main/kotlin/dev/lattenero/brain/memory/Lifecycle.kt`.
