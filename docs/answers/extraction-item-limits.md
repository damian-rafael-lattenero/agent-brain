# Limits the extraction parser enforces on each item

**Canonical answer for:** `extraction-item-limits` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05 against code and web research.
**Supersedes for this answer:** the parser summary in `docs/adr/ADR-008-memory.md`. The ADR stays on disk as the memory design record.

## Question

What limits does the extraction parser enforce on each item?

## Answer

Per extracted item, the parser enforces four limits:

- **Minimum 8 characters**: anything shorter is dropped.
- **Maximum 300 characters**: longer items are clipped to 300.
- **Deduplication**: repeated items are collapsed.
- **Maximum 10 items per kind**: facts, decisions and preferences are each capped at 10.

The summary is limited separately to **500 characters**.

## Details

- The constants are `MIN_ITEM_CHARS = 8`, `MAX_ITEM_CHARS = 300`, `MAX_ITEMS_PER_KIND = 10` and `MAX_SUMMARY_CHARS = 500`, enforced in the pure parse step, not left to the model's good behavior.
- Shape and limits are different layers: the schema constrains the JSON shape, the validator enforces caps and types, and anything that fails is an `ExtractionInvalid` for quarantine, never a silently dropped turn.
- Transcript size is a separate concern: `TRANSCRIPT_CAP = 6000` characters and `CHUNK_CAP = 3500`, so a long turn is split at a line boundary and extracted in chunks. Those caps bound the input, not an item.
- This matches the standard structured-output pattern: provider schema first, then a validation layer with length constraints and dedup, then observation of the rejects. The caps keep one verbose turn from flooding the store with hundreds of low-value claims.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/MemoryExtractor.kt`: the four constants, the `length >= MIN_ITEM_CHARS` filter, `take(MAX_ITEM_CHARS)`, the per-kind cap and the summary clip.
- `docs/adr/ADR-008-memory.md`: the parser "enforces types, drops items under 8 chars, clips at 300 chars, dedups, caps at 10 per kind".
- Web research on LLM structured outputs: schema validation plus a second validation layer with length constraints is the recommended production pattern.
