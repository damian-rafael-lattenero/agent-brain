# Which model extracts memories from the turns

**Canonical answer for:** `extraction-model-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.

## Question

Which model extracts memories from the turns?

## Answer

**deepseek-v4.1-flash**, called through an OpenAI-compatible relay. It extracts memories from each completed turn under a strict schema producing `{facts[], decisions[], preferences[], summary}`. The small local Ollama model was retired as the production extractor after measurement showed the stronger remote model recovering degraded giant-turn extraction.

## Evidence

- `docs/adr/ADR-008-memory.md` (extractor model).
- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryExtractor.kt` (schema).
