# Why an old memory stopped appearing in search results

**Canonical answer for:** `memory-lifecycle-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

Why did an old memory stop showing up in search results?

## Answer

Its life weight fell below the forgetting floor. Life weight is salience times half-life decay, measured from `last_accessed` (or `created_at` at birth):

- `FORGET_FLOOR = 0.125` is the archive threshold;
- at or above `0.125` the memory is at least `COOLING`;
- below `0.125` it is **forgotten**, meaning excluded from both search legs.

The row is never deleted. A search hit reinforces it (+0.1 salience) and can bring it back. Three half-lives of silence take a salience-1.0 memory to the floor.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/Lifecycle.kt` (`FORGET_FLOOR`, state thresholds).
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt` (forgotten rows excluded from both legs).
