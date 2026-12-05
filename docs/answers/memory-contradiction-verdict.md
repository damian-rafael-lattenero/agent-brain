# What governs whether a contradiction supersedes an older memory

**Canonical answer for:** `dream-reconcile-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the contradiction section of `docs/concept-map.md`. The concept map stays on disk unchanged.

## Question

What governs whether a contradiction supersedes the older memory?

## Answer

The **judge** governs it. A model verdict classifies the relation between the new statement and the old one as `Same`, `Supersede` or `Distinct`, and only a `Supersede` verdict supersedes the old memory. The judge decides the relation; it never rewrites content. State changes are verdict-driven and nothing else.

## Details

- `Same`: the two statements say the same thing, so dedup merges them (reinforce the oldest, absorb the restatement).
- `Supersede`: the new statement updates or contradicts the old one, so the old claim is stamped `invalid_at`. Invalidation is not deletion; the row stays as history.
- `Distinct`: both statements can be true, so nothing changes.
- An unparseable judge answer degrades to `Distinct`. If the provider never answers, the verdict is skipped and is a no-op: no state change, no retry storm, because the write path must never block on chat.
- The write path protects the contradiction before the judge runs: worker inserts use `DuplicatePolicy.JUDGE`, so a high-similarity contradiction lands provisionally instead of being absorbed into the stale row.

## Not current behavior

An alarm that asks the owner to decide each collision, with an internet lookup for the source of truth first, is a requested change. Today the judge decides automatically; no human-in-the-loop alarm exists.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt` (Same/Supersede/Distinct, verdict-driven state changes only).
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt` (`DuplicatePolicy.JUDGE`).
