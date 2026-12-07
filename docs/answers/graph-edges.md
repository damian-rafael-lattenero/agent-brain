# Which edge kinds connect two memories

**Canonical answer for:** `graph-edges-literal` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-07.
**Supersedes for this answer:** `core/src/main/kotlin/dev/lattenero/brain/memory/Edges.kt`.

## Question

Which edge kinds connect two memories?

## Answer

Three edge kinds:

- **related**: two memories whose cosine similarity is inside the related band, similar but not duplicates;
- **cooccur**: memories that appeared together in the same turn or search;
- **temporal**: memories from the same session within the temporal window.

They are represented by `EdgeKind(RELATED, COOCUR, TEMPORAL)` and stored in `memory_edges` with a unique `(src_id, dst_id, kind)` row.

## Evidence

- `core/src/main/kotlin/dev/lattenero/brain/memory/Edges.kt`.
- `core/src/main/resources/migrations/0005_memory_edges.sql`.
