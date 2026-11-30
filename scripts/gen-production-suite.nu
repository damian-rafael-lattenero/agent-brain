#!/opt/homebrew/bin/nu
# gen-production-suite.nu — one-shot generator for evals/suites/production-recall.json:
# the 41 known-answer cases of recall-core + real-questions, fused verbatim into a
# LIVE suite (kind recall, gate 0.6). A generator, not a hand-written file: the
# cases stay byte-identical to their suites, and a change upstream re-runs this.

let rc: record = (open evals/suites/recall-core.json)
let rq: record = (open evals/suites/real-questions.json)
let desc: string = 'DRAFT ground truth of the production row (the brain-instrument unit): the 41 known-answer questions of recall-core and real-questions, meant to run LIVE (kind recall, nothing seeded — the EvalRunner live branch keeps the production query log real traffic). MEASURED 30/11, first live run: 0/41. That is NOT a retrieval regression: none of the expected FIXTURE basenames exists in the production corpus (SQL count over documents: 0 of 41), while the knowledge is real under other names (the 727001 fact lives in Config.kt and ADR 0007; bus-contract content lives in docs/book chapters). Each case needs its expected uri REMAPPED to the real document before the nightly reads this suite; until then it is a manual probe. Gate 0.6 is provisional and moves with the remap as a reviewable diff, never a silent relaxation.'
{
    name: 'production-recall'
    kind: 'recall'
    gate: 0.6
    live: true
    description: $desc
    cases: ($rc.cases ++ $rq.cases)
} | save --force evals/suites/production-recall.json
let check: record = (open evals/suites/production-recall.json)
print $"cases: ($check.cases | length) · live: ($check.live) · gate: ($check.gate)"
