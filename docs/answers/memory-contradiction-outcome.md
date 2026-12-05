# What happens when a new fact contradicts an older one

**Canonical answer for:** `dream-reconcile-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the contradiction traces in `MemoryEvalLegs.kt`, `Dream.kt` and `migrations/0006_memory_invalidation.sql`. Those files stay on disk.

## Question

What happens when a new fact contradicts an older one?

## Answer

The older memory is **invalidated** and the new one **supersedes** it. The old row is stamped `invalid_at` (Zep-style invalidation), the new row becomes the active claim, and recall stops returning the old one. Invalidation is not deletion: the old row stays in the database as history.

## Details

- On the way in, a high-similarity new fact is inserted provisionally under `DuplicatePolicy.JUDGE`, so a contradiction is judged instead of being silently absorbed into the stale row.
- The judge returns `Supersede` for an update or contradiction. Only then does the state change happen; `Same` merges and `Distinct` leaves both claims alone.
- Recall and every read path filter on `invalid_at IS NULL`, so the superseded claim disappears from answers while remaining auditable in the table.
- If the judge cannot be reached or answers garbage, nothing is invalidated: a skipped or unparseable verdict is a no-op, never a guess.
- This is why near-duplicate pairs with one invalidated row are normal lifecycle, not corruption.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt` (`Supersede` stamps `invalid_at`, invalidation is not deletion).
- `core/src/main/sqldelight/dev/lattenero/brain/db/sq/Memories.sq` (recall filters `invalid_at IS NULL`; invalidation is an `UPDATE ... SET invalid_at = now()`).
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt` (provisional insert under `JUDGE`).
