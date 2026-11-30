#!/opt/homebrew/bin/nu
# gen-production-suite.nu — one-shot generator for evals/suites/production-recall.json:
# the 41 known-answer cases of recall-core + real-questions, fused verbatim into a
# LIVE suite (kind recall, gate 0.6). A generator, not a hand-written file: the
# cases stay byte-identical to their suites, and a change upstream re-runs this.

let rc: record = (open evals/suites/recall-core.json)
let rq: record = (open evals/suites/real-questions.json)
let desc: string = 'The honest production row (the brain-instrument unit): the 41 known-answer questions of recall-core and real-questions against the LIVE store, nothing seeded or indexed — the number the fixture suites cannot give (fixture blindness: 33/33 and 8/8 in the lab, but recall@5 0.659 / MRR 0.554 against the real 20.7k-doc corpus, probe-rerank 18/11). A case passes when the expected document shows up in the top 5 hybrid hits of the deployed brain; a uri is matched as a path suffix, so the file reads the same on every machine. Gate 0.6 sits under the measured 0.659 baseline: the first nights pass, a regression speaks, and the gate moves as a reviewable diff, never a silent relaxation. In-process by construction (EvalRunner live branch) — the production query log stays real traffic.'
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
