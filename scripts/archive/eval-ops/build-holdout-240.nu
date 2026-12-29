#!/Users/lattenero/.local/bin/nu-nightly
# Build 240 answerable held-out questions, disjoint from both earlier probes.
# Every question comes from cached Doc2Query and has a known source document.

type Sample = record<uri: string, questions_text: string>
type HoldoutCase = record<type: string, id: string, question: string, uri: string, needles: list<string>, alternateUris: list<string>>

const V1: path = "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150.json"
const V2: path = "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150-v2.json"
const OUT: path = "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-240.json"
const SQL: string = "select json_agg(row_to_json(t)) from (select d.uri, d.questions_text from documents d where d.questions_text is not null and d.questions_text <> '' and length(d.content) > 1500 and d.uri not like '%/docs/answers/%' and d.uri not like '%/evals/%' and exists (select 1 from chunks c where c.doc_id = d.id and c.embed_model = 'qwen3-embedding-8b') order by random() limit 800) t;"

def main []: nothing -> nothing {
    let v1Uris: list<string> = (open --raw $V1 | from json | get cases.uri)
    let v2Uris: list<string> = (open --raw $V2 | from json | get cases.uri)
    let excluded: list<string> = ($v1Uris ++ $v2Uris | uniq)
    let raw: string = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $SQL | str trim)
    let sampled: list<Sample> = ($raw | from json)
    let samples: list<Sample> = ($sampled | where {|sample| $sample.uri not-in $excluded} | first 240)
    if ($samples | length) != 240 {
        error make {msg: $"expected 240 disjoint samples, got ($samples | length)"}
    }
    let cases: list<HoldoutCase> = ($samples | enumerate | each {|row|
        let questions: list<string> = ($row.item.questions_text | lines | each {|line| $line | str trim | str trim -l -c '-' | str trim} | where {|line| ($line | str length) > 20})
        if ($questions | is-empty) {
            error make {msg: $"no cached question for ($row.item.uri)"}
        }
        {
            type: "recall"
            id: $"holdout-240-($row.index + 1 | fill -a r -c '0' -w 3)"
            question: ($questions | first)
            uri: $row.item.uri
            needles: []
            alternateUris: []
        }
    })
    {
        name: "holdout-240"
        kind: "recall"
        gate: 0.0
        answerGate: 0.0
        evidenceGate: 0.0
        candidateGate: 0.0
        live: true
        description: "FROZEN 240-question answerable-only blind probe, sampled 2026-12-05 from cached Doc2Query. Every URI is disjoint from holdout-150 and holdout-150-v2, so neither earlier sample nor its misses is reused. No needles or alternates are curated. Diagnose misses before any repair; only proven content gaps may receive a new entry."
        cases: $cases
    } | to json | save --force $OUT
    print $"frozen: ($cases | length) answerable, disjoint cases -> ($OUT)"
}
