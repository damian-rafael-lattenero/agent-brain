# Memory half-life, forgetting floor and access reinforcement

**Canonical answer for:** `memory-lifecycle-literal`, `memory-lifecycle-paraphrase` and `memory-recall-access-bump` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for these answers:** `core/src/main/kotlin/dev/lattenero/brain/memory/Lifecycle.kt`, `MemoryStore.kt` and `Config.kt`, which remain the implementation.

## Default half-life

A memory's default half-life is **30 days**. The configuration default is `"memory_half_life_days" to 30`; the same value feeds salience decay and lifecycle classification.

## Why an old memory stopped appearing

Life weight is salience times half-life decay, and decay is measured from the last access (`last_accessed`, or `created_at` at birth). Classifications:

- `ACTIVE`: life weight at or above `0.5`.
- `COOLING`: life weight from `FORGET_FLOOR = 0.125` up to `0.5`.
- `ARCHIVED` / forgotten: life weight below `0.125`; the row is **forgotten** by excluding it from both search legs, never deleted.

Three half-lives of silence take salience `1.0` down to the forgetting floor. So an old memory can stop appearing because its life weight fell below `0.125`, not because the row was deleted.

## When search returns a memory

A returned memory **bumps `last_accessed`** and raises salience by `SEARCH_REINFORCE_STEP = 0.1`. That access-reinforces signal makes use keep a memory alive; a dedup merge is stronger, adding a full `1.0`.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/Lifecycle.kt` (`FORGET_FLOOR`, state thresholds).
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt` (`SEARCH_REINFORCE_STEP`, `last_accessed` refresh).
- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt` (`memory_half_life_days`).
