# What happens when the embedding model changes

**Canonical answer for:** `embedding-model-change-reindex` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `docs/adr/ADR-004-embedding-dimension.md` and `docs/answers/embedding-dimensions.md`.

## Question

What has to happen when the embedding model changes?

## Answer

A new embedding model requires a **fresh database** and a full re-index. Vectors are not migrated in place:

- the stored dimension is a database property (`brain_meta.embed_dim`);
- startup refuses to continue when the configured dimension and the stored one mismatch;
- every query filters by `embed_model`, because cosine similarity across different embedding models is meaningless;
- indexing re-embeds every document with the new model.

Changing the model is therefore a new-corpus operation, never a per-call switch.

## Evidence

- `docs/adr/ADR-004-embedding-dimension.md`.
- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt` (dimension check).
- `docs/answers/embedding-dimensions.md`.
