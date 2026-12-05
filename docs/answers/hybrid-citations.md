# Where the citations of a retrieval hit point

**Canonical answer for:** `hybrid-citations-paraphrase` in `evals/suites/production-recall.json`.
**Status:** current, verified 2026-12-05.
**Supersedes for this answer:** the citation summary in `docs/ai-engineering-map-and-dictionary.md` (it names the uri but not the ordinal) and the passage list in `docs/book/C6.md`. Both stay on disk.

## Question

Where do the citations of a retrieval hit point?

## Answer

Each citation points at the source document through its **uri** (the absolute file path of the document the passage came from). A hit carries `uri`, `title`, `heading` and **ordinal**, so the citation identifies both the document and the passage's position inside it.

## Details

- The uri is the provenance: the answer the model assembles cites those document paths, and a reader can open the file and check the passage.
- The ordinal is the chunk's position within that document, which is what lets a citation distinguish two passages from the same file.
- Both the vector leg and the full-text leg rank passages of the same corpus, and RRF fuses them without changing provenance: a hit keeps its uri, title, heading and ordinal regardless of which leg voted for it.
- The grounding evaluation checks exactly this pair: the expected uri and the ordinal of the supporting passage.

## Evidence

- `docs/book/C6.md`, step 8: "the top k, each with uri, title, heading and ordinal".
- `core/src/main/kotlin/dev/lattenero/brain/rag/RagService.kt` (hit shape and citation assembly).
