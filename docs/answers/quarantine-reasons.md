# Why a turn ends up in quarantine instead of the memory store

**Canonical answer for:** `quarantine-reasons-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the quarantine summary in `docs/adr/ADR-008-memory.md` and the inline comments of `MemoryExtractor.kt`. Both stay on disk; the ADR remains the design record.

## Question

Why would a turn end up in the quarantine instead of the memory store?

## Answer

Because the extractor's output could not be trusted, so it is stored in `memory_quarantine` with the raw text and the **reason** instead of being saved as memories. The three quarantine causes are **invalid** output, the **template-echo** failure, and truncation by the output cap.

## Details

- **Invalid output**: the answer is not JSON, is not a JSON object, does not match the schema, or has the wrong types (for example `facts` is not an array of strings). The parse fails closed and the raw text is quarantined.
- **template-echo**: a degraded model answers by echoing the prompt's own fields back. The template-echo rule exists since the 15/11 incident; echoes are quarantined so they are never stored as real memories.
- **Truncation**: the provider stopped at the output cap, so the JSON never closed. That is quarantined as `truncated`, not mislabeled as a generic parse error.
- A provider failure is different: the attempt is counted and the turn is retried on the next cycle, not quarantined. Too many attempts ends in quarantine with the reason recorded and the turn marked.
- Quarantine is observable: `GET /memory/quarantine` and the CLI `memory quarantine` show what the model produced and why it was rejected.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryExtractor.kt` (`ExtractionInvalid(reason, raw)`, the template-echo rule, the truncated-output branch).
- `docs/adr/ADR-008-memory.md` (three failure bins: invalid output, provider failure, too many attempts).
