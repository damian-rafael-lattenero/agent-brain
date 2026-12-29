#!/Users/lattenero/.local/bin/nu-nightly
# Build a second frozen held-out suite, disjoint from holdout-150's URIs.
# Questions still come from cached Doc2Query and no labels are curated.

type Sample = record<uri: string, questions_text: string>
type HoldoutCase = record<type: string, id: string, question: string, uri: string, needles: list<string>, alternateUris: list<string>>

const BASELINE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150.json"
const OUT: path = "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150-v2.json"
const SQL: string = "select json_agg(row_to_json(t)) from (select d.uri, d.questions_text from documents d where d.questions_text is not null and d.questions_text <> '' and length(d.content) > 1500 and d.uri not like '%/docs/answers/%' and d.uri not like '%/evals/%' and exists (select 1 from chunks c where c.doc_id = d.id and c.embed_model = 'qwen3-embedding-8b') order by random() limit 500) t;"

def main []: nothing -> nothing {
    let baselineUris: list<string> = (open --raw $BASELINE | from json | get cases.uri)
    let raw: string = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $SQL | str trim)
    let sampled: list<Sample> = ($raw | from json)
    let samples: list<Sample> = ($sampled | where {|sample| $sample.uri not-in $baselineUris} | first 150)
    if ($samples | length) != 150 {
        error make {msg: $"expected 150 disjoint samples, got ($samples | length)"}
    }
    let cases: list<HoldoutCase> = ($samples | enumerate | each {|row|
        let questions: list<string> = ($row.item.questions_text | lines | each {|line| $line | str trim | str trim -l -c '-' | str trim} | where {|line| ($line | str length) > 20})
        if ($questions | is-empty) {
            error make {msg: $"no cached question for ($row.item.uri)"}
        }
        {
            type: "recall"
            id: $"holdout-v2-($row.index + 1 | fill -a r -c '0' -w 3)"
            question: ($questions | first)
            uri: $row.item.uri
            needles: []
            alternateUris: []
        }
    })
    {
        name: "holdout-150-v2"
        kind: "recall"
        gate: 0.0
        answerGate: 0.0
        evidenceGate: 0.0
        candidateGate: 0.0
        live: true
        description: "FROZEN second blind generalization probe, sampled 2026-12-05 from cached Doc2Query questions and disjoint from holdout-150 URIs. No corpus changes followed the v1 miss audit: all 12 v1 misses were ranking problems. No needles or alternates are curated. Do not edit corpus or labels in response to misses."
        cases: $cases
    } | to json | save --force $OUT
    print $"frozen: ($cases | length) disjoint cases -> ($OUT)"
}
