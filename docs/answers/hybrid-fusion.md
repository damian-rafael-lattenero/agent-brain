# How the vector and full-text rank lists are combined

**Canonical answer for:** `hybrid-retrieval-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `docs/book/C6.md`, which remains the full chapter.

## Question

How are the vector and full-text rank lists combined?

## Answer

They are combined with **reciprocal rank fusion (RRF)**. Each leg contributes `1.0 / (60 + rank)`; the two contributions are summed per chunk, and the highest fused score wins. A chunk found by both legs therefore outranks a chunk found by one. The constant **60** softens the difference between adjacent ranks.

The vector leg is an exact cosine scan; the full-text leg uses `websearch_to_tsquery` over the indexed text. The fused list is then cut at the requested depth.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/rag/RagStore.kt` (`searchRag`, `1.0 / (60 + l.r)`).
- `core/src/main/kotlin/dev/lattenero/brain/rag/Rrf.kt`.
- `docs/book/C6.md`.
