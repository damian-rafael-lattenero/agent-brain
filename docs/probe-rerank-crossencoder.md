---
title: "Reranker evidence: cross-encoder, listwise winner guard and context experiments"
---
# Probe: cross-encoder rerank over the production corpus (unit 2 of the arc)

> Created: 2026-11-18 · Status: VERDICT'D, integration PARKED with reopen conditions
> The probe law: a probe is worth running only if it can FLIP a decision. Two
> models ran; one flipped the mechanism question, and both exposed a bigger one.

## Method

For every case of `recall-core` (33) and `real-questions` (8): retrieve the
top-10 fused hits from the PRODUCTION corpus (20.7k docs / 72.9k chunks) via
the in-process CLI (`agent-brain query --k 10` — never the HTTP boundary, so
the usage-query log stays real traffic), score every (query, chunk-content)
pair with a local cross-encoder, re-rank the top-10, and grade BOTH orders
against the suites' ground truth with EvalRunner's own match rule
(`uri.endsWith(expected)`) and metric definitions. Scratch engine: a venv with
`sentence-transformers` on Apple-Silicon MPS; candidates exported once to
`/tmp/rerank-probe/candidates.json` (41 cases × 10 hits = 410 pairs).

## Numbers (41 cases, identical candidate sets, only the order differs)

| engine | MRR | recall@1 | recall@5 | nDCG@5 | improved / regressed |
|---|---|---|---|---|---|
| fused order (the hybrid RRF, untouched) | 0.554 | 0.439 | 0.659 | 0.614 | — |
| `cross-encoder/ms-marco-MiniLM-L-6-v2` | 0.457 | 0.317 | 0.683 | 0.540 | 4 / 13 |
| `BAAI/bge-reranker-base` | **0.608** | **0.537** | **0.732** | **0.655** | **10 / 3** |

Per-suite, bge-reranker-base vs fused: recall-core improved 10 / regressed 3;
real-questions improved 0 / **regressed 4** (3 of the 8 real questions never had
the expected doc inside the candidate set — no reranker can recover what was
never retrieved).

## Verdicts

1. **Mechanism (the question the probe was built to flip): the cross-encoder
   WINS — the first rerank mechanism that ever beat the fusion on this house's
   data.** The two listwise-LLM verdicts stand (B2: recall@1 0.350 vs 0.850;
   U2: +0.004 MRR for 100–1000× latency), but those tested the WRONG mechanism.
   A proper pointwise cross-encoder lifts recall@1 +0.098 and recall@5 +0.073
   over the identical candidates. MiniLM (general domain, 22M) still loses —
   model quality is not optional.
2. **Integration: PARKED, not shipped.** What blocks it:
   - the real-queries subset regressed (0 improved / 4 regressed) — the lift
     lives on the curated cases, not (yet) on what production actually gets
     asked;
   - latency ~25–50× on the interactive path (MPS ~0.5–1 s per query's top-10
     vs 20–33 ms retrieval), and integration means a JVM inference engine
     (ONNX Runtime/DJL) plus a model artifact;
   - the usage eval (unit 1) is the instrument that will say whether production
     traffic actually misses at the top ranks — reopen when it does.
   Reopen conditions: (a) the usage ledger shows sustained rank misses on real
   traffic, (b) an ONNX/DJL path makes the second stage cheap enough, (c) a
   reranker tuned for technical corpora.
3. **THE BIGGER FINDING — the fixture suite is blind to production.** The same
   33 recall-core questions that score 33/33 (recall@5 1.0, MRR 0.985) against
   the curated fixture corpus score **recall@5 0.697 / MRR 0.608** against the
   full production corpus. The suite measures the fixture; production is a
   different, harder game. The usage eval is now the honest instrument, and
   corpus/retrieval quality — not reranking — is where the headroom lives.
   (Candidate follow-up: a production-grounded recall suite — same questions,
   corpus = the real 20.7k docs — as the bridge between the two worlds.)

## Relation to the recorded verdicts

- B2 (`ca787d7`) and U2 stand UNCHANGED for the FULL-LIST form: that form stays default OFF.
- **2026-12-05 update:** a different bounded form shipped as the product
  default. It reranks only the five documents already selected, with
  title/heading/file and 600-char snippets, and may only permute them, so
  top-5 membership cannot regress. Blind 540-question measurement: rank 1
  63.0% → 80.4%, top-5 held at 93.3% (504/540); production 59/60 answer and
  evidence, 60/60 candidate. This does not change the cross-encoder probe's
  parked status.
- This probe adds the mechanism taxonomy to the runbook: listwise-LLM ✗ (×2),
  pointwise cross-encoder ✓ on curated candidates / ✗ on real queries (so far),
  bi-encoder second leg (the bilingual expansion) ✓ additive by construction.

## 2026-12-08 — the bounded cross-encoder, second read (dev-120)

Method: 120 fresh questions (`dev-120`, disjoint from every frozen holdout);
the product retrieval's depth-50 candidate set exported per case from the
in-process CLI with the live config; `BAAI/bge-reranker-base` scored every
(question, chunk) pair; the order took the top five under the product's
diversity cap. Baselines: the shipped listwise rerank report (k=5) and the
depth-50 pool's own order.

| order | top-5 | top-1 | MRR |
|---|---:|---:|---:|
| depth-50 pool, no rerank | 108/120 | 74/120 | 0.745 |
| shipped listwise rerank (k=5) | 112/120 | 97/120 | 0.860 |
| CE over top 5 | 108 | 96 | 0.836 |
| CE over top 10 | 111 | 94 | 0.836 |
| **CE over top 20, full content, 512 tokens** | **117** | **97** | **0.875** |
| CE over top 20, 600-char snippets | 112 | 77 | 0.748 |
| CE over top 20, title + 600-char snippets | 104 | 65 | 0.676 |

The production artifact (int8 ONNX, 279 MB, `model-int8.onnx`) reproduces the
mechanism on CPU: 116/99/MRR 0.881; fp32-to-int8 score correlation 0.983;
20 pairs cost 4.3 s p50 at 512 tokens, 1.7 s at 256. Input shape matters more
than model size here: truncating to the LLM's 600-char snippet destroys the
top-1 lift, so the stage sees full chunk content up to 512 tokens.

Verdict: the mechanism clears the dev gate that was fixed before the run
(top-5 ≥ 114, top-1 ≥ 97) with the artifact that ships. It is integrated as
`rag_rerank_stage = listwise | cross | cross_then_listwise` (default
`listwise`); the curated 240 suite and the one-shot frozen-holdout
verification decide the product config.

## 2026-12-08 — CE membership + listwise order (the hybrid), dev-120

The CE-only holdout read exposed the split: on `holdout-240` the CE lifted
top-5 to 96.6% (229/237, frozen listwise 220) but dropped top-1 to 70.0%
(166, frozen listwise 188). Membership and ordering want different
instruments, so the pre-declared hybrid gives each one its own: the CE picks
the five out of 20 candidates (diversity cap intact), then the shipped
listwise rerank permutes those five — it can only reorder, never replace, so
top-5 keeps the CE's lift.

Offline probe (CE int8 local + the product `Rerank` prompt on
`deepseek-v4.1-flash`, temperature 0; no embeddings leg, so a 429 cannot
abort the measurement):

| order | top-5 | top-1 | MRR |
|---|---:|---:|---:|
| shipped listwise (k=5) | 112/120 | 97/120 | 0.860 |
| CE over top 20 alone | 116/120 | 99/120 | 0.881 |
| **CE five → listwise order** | **116/120** | **100/120** | **0.895** |

0 chat failures; 9 top-1 fixed vs 6 broken against listwise (net +3). The
ordering stage earns its keep on a better five: +4 top-5 and +3 top-1 over
the shipped path, +1 top-1 over the CE's own order. Dev gate cleared again.

The product path through `agent-brain eval --rerank` (`rerankStage =
cross_then_listwise`, same suite) confirms the mechanism at **118/120 top-5,
100/120 top-1, MRR 0.900, p50 15.3 s, p95 24.0 s, exit 0** — better than the
offline probe on membership (118 vs 116) and equal on top-1. The eval now
logs one line per graded case (`eval <suite>: case n/N rank=r ms`), so a long
run announces itself and a silent log is the stall signal.

The product path itself answered `reranked=true` with five hits on a live
query (`cross_then_listwise`, 33.6 s cold). Two `agent-brain eval` attempts
died before the first case: the OpenCode embeddings endpoint answered HTTP 429
"inference service is overloaded" (14:31 and 14:49), an infrastructure
failure, not a stage failure — which is why the mechanism measurement above
runs the chat leg only and leaves every embedding to the existing corpus.

## 2026-12-08 — the frozen paired verification (534 cases): NO SHIP

Both stages ran the three frozen suites ONCE each, back to back, on the same
live corpus, through the same pinned binary (`fcab8c3`). Corpus receipt:
`docs=2437 chunks=8373 maxchunk=57352 last_index=2026-12-08T18:17:56Z`,
fingerprint `976872513e42548b202b4104841ffcf0`. The morning numbers in the
section above ran on the PREVIOUS corpus (the live store was reindexed at
18:17Z): they are not comparable to these and are kept only as history.

| suite (cases) | hybrid top-5 / top-1 | listwise top-5 / top-1 |
|---|---|---|
| holdout-240 (237) | 224 / 185 | 223 / 188 |
| holdout-150-v2 (149) | 139 / 121 | 136 / 118 |
| holdout-150 (148) | 134 / 115 | 133 / 117 |
| **total (534)** | **497 (93.1%) / 421 (78.8%)** | **492 (92.1%) / 423 (79.2%)** |

Paired per case: top-5 fixed 19 / broken 14 (net +5, inside the binomial
noise of 534), top-1 fixed 19 / broken 21 (net −2). The hybrid is a wash on
quality and costs 2.1× the latency (p50 9.6/9.6/8.2 s vs 4.6/4.2/5.1 s).

Verdict: **not shipped.** `rag_rerank_stage` stays `listwise`; the CE stage
remains integrated behind the flag (`cross`, `cross_then_listwise`), with the
model, the DJL plumbing and the laws as the reusable asset. The frozen goal
(top-5 ≥ 508, top-1 ≥ 428) is missed by BOTH stages on this corpus: the
frontier is ~92–93% top-5 and ~79% top-1, and the reranker is not what stands
between it and 95/80.

Found while running: a `while`→fold refactor of `Chunker.windows()` had
changed the corpus (it emitted a short tail window whenever
`length − start ∈ (step, target)`). Fixed in `fcab8c3` (one condition + two
laws), restoring the pre-refactor boundaries — any binary deployed before
that commit must not run an index.

## 2026-12-09 — the exact-name law: dev +9, fresh set 0 → REVERTED

Hypothesis: a question that names an identifier verbatim gets the document
that carries it, and the enriched extractor (bare camelCase, dotted, snake)
feeds the document selection too. Dev-120 (listwise, kap 5.10.0, one corpus):
baseline 113/94 → law 117/103 (+4 top-5, +9 top-1, no latency change).

Then the generalization check, on a FRESH frozen set (`holdout-fresh-200`,
200 cases, sha256 `c5ebd0f1…`, disjoint from the 869 URIs every earlier suite
spent):

| holdout-fresh-200 | top-5 | top-1 |
|---|---|---|
| baseline | 184 (92.0%) | 162 (81.0%) |
| exact-name law | 184 (92.0%) | 161 (80.5%) |

No transfer: the dev lift lived in identifier-shaped cases that Doc2Query
questions rarely are. The law was reverted (`2423895`) — the live path
carries no unproven rule. Measured frontier on untouched cases: **92.0%
top-5, 81.0% top-1** — the top-1 goal is met, and the remaining gap is top-5
membership/corpus, which no reranker rule closes.

## 2026-12-09 — wider listwise + winner guard + longer context: SHIPPED

Root decomposition on dev-120: all 120 expected documents appeared in the
relaxed depth-50 diagnostic pool. The headroom was therefore selection and
ordering, not missing corpus documents. The shipped mechanism:

- `listwiseDepth = 20`: the existing listwise model reads a bounded window.
- `SNIPPET_CHARS = 1200`: title, heading, filename and enough chunk content to
  contain the answer; 600 characters was the measured truncation loss.
- `Rerank.promoteWinner`: only the model's first choice leads. The other slots
  come from the original five, so an outside winner changes exactly one member.
  A failed verdict leaves the original five untouched. No extra model call.

Dev-120 selected the final values at **106/120 top-1 (88.3%)** and **118/120
top-5 (98.3%)**, MRR 0.930. Against the 600-character winner guard on the same
corpus: 12 top-1 fixed / 3 broken, 3 top-5 fixed / 0 broken.

Three frozen verifiers, each sampled disjoint from every earlier suite and used
only after dev selection:

| frozen arm | top-1 | top-5 | verdict |
|---|---:|---:|---|
| v2 baseline / full 20-order | 157/200 / 162/200 | 187/200 / 186/200 | NO SHIP: top-5 regression |
| v3 baseline / winner, 600 | 164/200 / 165/200 | 190/200 / 190/200 | NO SHIP: top-5 not strictly >95% |
| **v4 baseline / winner, 1200** | **162/200 / 173/200** | **190/200 / 192/200** | **SHIP** |

Final untouched v4: top-1 **81.0% → 86.5%**, top-5 **95.0% → 96.0%**; paired
top-1 fixed 17 / broken 6, top-5 fixed 7 / broken 5. Baseline/variant p50
4.7/8.1 s and p95 12.0/15.5 s; the predeclared p95 rejection limit was 2x.
Suite SHA-256 `cd38032a…dd12`; corpus fingerprint `0d5cc5e1…6dda` was identical
before, between and after the arms. `build detektAll` exited 0.

Also fixed at the eval boundary: an optional gate of `0.0` now means disabled
even when its evidence is unmeasured; a positive gate without measurements still
fails honestly. Merge `dfb3960`; deployed `/ready` 200. Live gold trivia returns
`insufficient_evidence`; the real breaker question returns grounded text with
supporting citations.

Residual headroom is explicit: 27/200 not top-1 and 8/200 outside top-5. No
further synthetic tuning without new real-traffic evidence.

## 2026-12-09 — query-centered context, document titles, learned ranker: v5 SHIP

The final candidate centers each 2,000-character reranker window on query
lexical and exact-name anchors instead of taking the prefix. Owned docs may
declare a descriptive `title:` in closed frontmatter; the URI stays stable, so
suite labels do not move. Five documents adopted it.

A URI-grouped pairwise ranker was trained from eight spent reports: 4,134 pairs,
1,136 training groups, 293 validation groups, validation accuracy 88.9%. It was
tested in the combined candidate and **rejected from the default path**: on the
same rewritten corpus the context/title candidate scored 114/120 top-1 while
adding the ranker dropped it to 90/120. The trainer, model artifact and opt-in
runtime remain as an experimental asset; production uses the listwise winner.

| v5 arm (139 untouched cases) | top-1 | top-5 | p50 / p95 |
|---|---:|---:|---|
| baseline | 120 (86.3%) | 134 (96.4%) | 5.1 / 8.6 s |
| **context + titles** | **128 (92.1%)** | **136 (97.8%)** | 6.2 / 10.0 s |

Paired: top-1 fixed 13 / broken 5; top-5 fixed 4 / broken 2. Candidate reach at
depth 50 was 139/139. Suite SHA-256 `9f239430…8920`; corpus fingerprint
`ecb2b433…604` stayed identical before, between and after the arms.

After merge (`cd3c19c`), the five declared titles were force-indexed from master
and verified in `documents.title`; all 8,384 chunks carry `qwen3-embedding-8b`
at 4,096 dimensions with zero missing vectors. On the final titled corpus,
dev-120 scores **115/120 top-1 (95.8%)** and **120/120 top-5 (100%)**, MRR
0.979. The final `make ci` battery is green: 620 tests completed, 6 skipped.
