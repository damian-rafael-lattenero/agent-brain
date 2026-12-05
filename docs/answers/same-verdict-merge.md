# What a Same verdict does to the two rows

**Canonical answer for:** `same-verdict-reinforces-oldest` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05 against code and the database schema.
**Supersedes for this answer:** the verdict comment in `core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt`. The source file stays untouched.

## Question

What does a Same verdict do to the two rows?

## Answer

It merges them into one: the oldest row is **reinforced** and the restatement is absorbed. The surviving memory is the original, oldest row, with its reinforcement recorded through the row's `salience`; the duplicate stops existing as a separate live memory. One memory said twice becomes one memory said with more confidence.

## Details

- `Verdict.Same` maps to `ReconcileAction.MergeIntoOld`, described in code as "reinforce the oldest, absorb the restatement", which is dedup's own merge.
- Oldest wins on purpose: the first occurrence keeps its identity and history, and later restatements add signal instead of replacing it. This is the same rule the dedup backfill applies, where a cluster has one surviving `keepId` and the absorbed ids are removed.
- Reinforcement is not a content rewrite. The model only chooses the verdict; it never edits what either row says.
- `Same` is one of three outcomes: `Supersede` stamps the old row `invalid_at` instead of merging, and `Distinct` changes nothing. Only `Same` reinforces.
- An exact replay is a different path and is absorbed silently with no salience bump; reinforcement belongs to a judged or detected duplicate, not to idempotent redelivery.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/Reconcile.kt`: `Same -> MergeIntoOld`, "reinforce the oldest, absorb the restatement".
- `core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt`: `Same` merges as dedup does; the model never rewrites content.
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryDedup.kt`: one surviving row per cluster, absorbed rows removed, reinforcement counted.
- Live database schema, 2026-12-05: `memories.salience` is the reinforcement signal, alongside `invalid_at` for the supersede path.
