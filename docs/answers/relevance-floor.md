# Which cosine similarity floor decides whether a retrieval is relevant

**Canonical answer for:** `relevance-confidence-floor` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05 against code, database and web research.
**Supersedes for this answer:** the confidence test paragraph in `docs/book/C6.md`. C6 stays on disk as the retrieval chapter.

## Question

Which cosine similarity floor decides whether a retrieval is relevant?

## Answer

**0.55**. The top passage's cosine similarity must be at least `CONFIDENCE_FLOOR = 0.55`, otherwise the retrieval is reported as not relevant. The constant lives in `RagService.kt` and the check is `topSimilarity >= CONFIDENCE_FLOOR`.

## Why 0.55 and not a rounder number

It is measured, not guessed. On 22/11, on the live corpus:

- Known-relevant queries had top-1 cosine similarity between **0.5686 and 0.7904**.
- Noise queries landed between **0.4341 and 0.5667**.

0.55 cuts the clear garbage (0.50 and below) with margin while keeping every relevant probe. The boundary band passes on purpose: a false "nothing relevant" on a real query costs more than a borderline hit served on noise, so the safe error direction is to pass.

## What the research says

There is no universal cosine threshold. Similarity distributions are embedding-model specific, so a floor has to be calibrated on labeled queries for the model and corpus in use, and re-checked when either changes. That is exactly how this constant was derived: a relevance band measured on real and noise queries, not a value copied from a blog post.

## Caveat on the current model

The 22/11 calibration used nomic-embed-text. Production now embeds with qwen3-embedding-8b, and `rag_query_log` does not persist per-query similarity, so a fresh calibration on qwen3 is still pending. The deployed floor remains 0.55 until that measurement replaces it.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/rag/RagService.kt`: `CONFIDENCE_FLOOR = 0.55`, the relevance check, and the recorded 0.5686–0.7904 / 0.4341–0.5667 bands.
- `docs/book/C6.md`: relevance iff top similarity is at least 0.55.
- Web research on RAG similarity thresholds: thresholds are model- and corpus-specific and must be calibrated; no universal value is defensible.
