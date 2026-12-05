# Production embedding model and dimensions

**Canonical answer for:** `embedding-dimensions-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** `docs/adr/ADR-004-embedding-dimension.md`, which records the older nomic/GLM choices. ADR-004 stays on disk as the design record for why the dimension is a database property.

## Question

Which embedding model does the brain use in production, and how many dimensions does it produce?

## Answer

Production uses **qwen3-embedding-8b** through OpenCode, and the live brain database stores **4096**-dimensional vectors: `brain_meta.embed_dim = 4096`.

The Ollama path (`nomic-embed-text`, 768 dimensions) is a legacy provider default, not the production path. Production retrieval, memory and evals all run on qwen3-embedding-8b at 4096 dimensions.

## Details

- `Config.kt` defaults: provider `opencode`, `opencode_model` = `qwen3-embedding-8b`; `ollama_model` = `nomic-embed-text` remains only as the Ollama provider default.
- The dimension is a database property, not a per-call choice. Migrations render `__EMBED_DIM__`, startup compares the stored value against the configured one and refuses to continue on mismatch, and providers validate every returned vector before storing it.
- Changing the embedding model or its dimension means a fresh database plus re-indexing. There is no in-place migration of vectors, and cosine similarity across different embedding models is meaningless, so every query filters by `embed_model`.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/config/Config.kt` (model defaults).
- Live `brain_meta` on the production database, read 2026-12-05: `embed_dim = 4096`.
- `docs/adr/ADR-004-embedding-dimension.md` (dimension-as-database-property law).
