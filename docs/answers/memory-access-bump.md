# What happens to last_accessed when search returns a memory

**Canonical answer for:** `memory-recall-access-bump` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

What happens to `last_accessed` when memories are returned by search?

## Answer

Returned memories are access-reinforced: **`last_accessed` refreshes** to the search time, and salience grows by `SEARCH_REINFORCE_STEP = 0.1` per hit. The refresh restarts the half-life decay clock, so a used memory stays alive longer. This is deliberately weaker than a dedup merge, which adds a full `1.0`.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt` (`SEARCH_REINFORCE_STEP = 0.1`, `reinforceSearch`).
- `core/src/main/kotlin/dev/lattenero/brain/memory/Lifecycle.kt` (`last_accessed` clock).
