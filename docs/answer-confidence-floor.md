---
title: "Answer confidence floor: calibrated abstention for weak retrieval evidence"
---
# The answer confidence floor — calibrated on real queries

> 2026-12-09 · status: LIVE (deployed 05:19, `/ready` 200) · commit `4402a31`

## What it decides

Before the answer lane spends a model call, it asks one question: does the
best served evidence clear the confidence floor? `QueryResponse.relevant` was
already computed from `topSimilarity` and `RagService.CONFIDENCE_FLOOR` — and
**nothing read it**. Out-of-domain questions were answered from five
irrelevant code chunks; the model had to notice by itself, and sometimes
didn't.

`AnswerService.answer` now refuses when `!retrieval.relevant`: no chat call,
`insufficient_evidence` with the honest answer. The hits still ride the
response, so the caller sees what was retrieved.

## The calibration (real traffic, not a suite)

`rag_query_log`, 1,509 graded queries. Two usable classes:

- **51** rows the judge marked with **zero relevant** served chunks — 49 of
  them genuine out-of-domain questions ("Who painted the Mona Lisa?",
  "What is the chemical symbol for gold?") and 2 in-domain questions the
  judge itself misgraded (their similarity, 0.86 and 0.74, says so).
- **17** rows the judge marked relevant (the only rows carrying a rank):
  14 at top-1, 3 at 2–5.

For each of the 68 (51 + 17) the product CLI scored the served five; the
signal is the best vector similarity:

| class | n | min | max | mean |
|---|---:|---:|---:|---:|
| judge: no relevant | 51 | 0.20 | 0.86 | 0.34 |
| judge: relevant | 17 | 0.51 | 0.86 | 0.74 |

Sweep:

| floor | out-of-domain flagged | in-domain falsely flagged |
|---:|---:|---:|
| 0.40 | 42/51 | 0/17 |
| **0.50** | **49/51** | **0/17** |
| 0.55 | 49/51 | 1/17 |
| 0.60 | 49/51 | 1/17 |

`CONFIDENCE_FLOOR` moved 0.55 → **0.50** (the two unflagged rows are the
judge's own misgrades, not misses). The old 0.55 was measured on
nomic-embed-text; the live embedder is qwen3-embedding-8b, and the floor is
embedder-specific.

## Receipts

- Live: `POST /rag/answer {"query":"What is the chemical symbol for gold?"}`
  → `insufficient_evidence`; `{"query":"when does the breaker fail fast?"}`
  → `grounded` with the breaker answer document as citation.
- Laws: `ConfidenceFloorTest` (floor boundary, null similarity) and
  `AnswerServiceTest` (a retrieval under the floor abstains **without a model
  call**; empty retrieval unchanged).
- The nightly's grounded gate stays green: `eval --suite real-questions`
  → **8/8, ok=true**.

## What to watch

`rag_query_log.answer_status` now records `insufficient_evidence` for
out-of-domain turns: the wild abstention rate is the next number. A turn that
abstains where the corpus did hold the answer is a corpus/ranking signal; a
turn answered from weak evidence is the failure this floor closed.
