# Which model answers the extraction under a schema

**Canonical answer for:** `extraction-schema-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the extractor-model note in `docs/ai-engineering-map-and-dictionary.md` and any earlier reference to a small local Ollama extractor. Those files stay on disk.

## Question

Which model answers the extraction under a schema? Which model extracts memories from the turns?

## Answer

**deepseek-v4.1-flash**, called through an OpenAI-compatible relay. It performs memory extraction in production under a strict structured schema.

## Details

- The model is asked for `{facts[], decisions[], preferences[], summary}` and is constrained to that schema (structured outputs / `json_object` depending on provider).
- The parser then enforces types, drops items under 8 characters, clips at 300, dedups and caps at 10 per kind. Anything that does not fit is an `ExtractionInvalid`, not a memory.
- The earlier small local Ollama default was retired after measurement showed the stronger remote model recovering degraded giant-turn extraction. Ollama remains a provider option elsewhere in the config, but it is not the production extractor.
- Extraction is separate from embedding: extraction is a chat task (deepseek-v4.1-flash), embeddings come from qwen3-embedding-8b.

## Evidence

- `docs/adr/ADR-008-memory.md`: "Extractor model: remote in production. deepseek-v4.1-flash through an OpenAI-compatible relay... under the same strict schema".
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryExtractor.kt` (schema parsing and `ExtractionInvalid`).
