# Near-duplicate pairs with an invalidated row are lifecycle, not corruption

**Canonical answer for:** `dedup-pairs-not-corruption` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the dedup/lifecycle note in `docs/concept-map.md`. The concept map stays on disk unchanged.

## Question

Are near-duplicate pairs with an invalidated row corruption?

## Answer

No. They are the normal memory **lifecycle**. The pair is what supersession looks like on disk: one row is the old claim, stamped `invalid_at`, and the other is the newer claim that replaced it. An **invalid** row in a near-duplicate pair is evidence the mechanism worked, not a sign of corruption.

## Details

- `Supersede` means the old row is invalidated with `invalid_at = now()`, never deleted. The pair therefore persists by design: the active claim plus its invalidated predecessor.
- Recall filters on `invalid_at IS NULL`, so the invalidated half never reaches an answer. Its presence in the table is history and audit trail, not a live duplicate.
- Dedup and supersession are different operations on similar text. Dedup handles `Same` (reinforce the survivor, absorb the restatement); a contradiction becomes `Supersede`, which intentionally leaves an invalidated row behind.
- The actual integrity invariant is about live rows: after a merge pass, no two active rows should sit at or above the duplicate threshold. An invalidated row is outside that check by design.
- Treating these pairs as corruption and deleting them would destroy the audit trail and the ability to explain why a memory changed.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt` (invalidation is not deletion).
- `core/src/main/sqldelight/dev/lattenero/brain/db/sq/Memories.sq` (recall excludes invalidated rows; invalidation is an UPDATE, not a DELETE).
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryDedup.kt` (dedup plan concerns live duplicates).
