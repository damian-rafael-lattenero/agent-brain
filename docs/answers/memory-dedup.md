# What happens when you save something you already told the brain

**Canonical answer for:** `memory-dedup-paraphrase` and `memory-dedup-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the dedup descriptions in `MemoryDedup.kt`, `MemoryStore.kt`, `docs/book/C4.md` and `zcode-bot-kotlin/docs/runbook.md`. Those files stay on disk; this is the single prose answer.

## Question

What happens when I save something I already told it?

## Answer

It is merged into the existing memory instead of stored as a second copy. An exact replay is absorbed silently, and a near-duplicate is either **reinforced** into the surviving row or sent to the judge, so the end state is one memory, not a pile of repeats.

## Details

- Exact replay: the same (event, kind, content) is absorbed silently. That is idempotence after a crash, never a salience bump.
- Near-duplicate detection: cosine similarity at or above 0.90 across all kinds and all sessions, filtered by `embed_model`, because cosine across different embedding models is meaningless.
- Worker path (`DuplicatePolicy.JUDGE`): the near-duplicate is inserted provisionally and left pending for the verdict pass, because a high-similarity status flip ("in progress" vs "complete") must be judged, not absorbed into the stale row.
- When the judge says `Same`, the oldest row is reinforced and the restatement is absorbed: one surviving memory with its reinforcement count raised.
- Manual saves (`saveManual`) keep the historical `MERGE` behavior: a near-duplicate is reinforced immediately.
- The backfill pass applies the same rule to history: cluster duplicates, reinforce the survivor, delete the absorbed rows, and re-planning an already-merged corpus yields an empty plan.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryStore.kt` (replay absorption, `DuplicatePolicy.MERGE`/`JUDGE`, reinforcement).
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryDedup.kt` (0.90 threshold, measured duplicate band, backfill plan).
- `core/src/main/kotlin/dev/lattenero/brain/memory/Verdict.kt` (`Same` merges by reinforcement).
