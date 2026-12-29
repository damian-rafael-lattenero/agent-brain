#!/Users/lattenero/.local/bin/nu-nightly
# Freeze the fifth untouched verifier: every remaining disjoint document.
# aliases: strict

use /Users/lattenero/Scripts/lib/log.nu [log-step]

type Sample = record<uri: string, questions_text: string>
type Samples = list<Sample>
type HoldoutCase = record<type: string, id: string, question: string, uri: string, needles: list<string>, alternateUris: list<string>>
type Cases = list<HoldoutCase>
type Suites = list<path>
type Uris = list<string>
type Questions = list<string>
type Body = string
type RawJson = string
type OutPath = path
type Size = int
type Query = string

const SUITES: Suites = [
    "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150.json"
    "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150-v2.json"
    "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-240.json"
    "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-fresh-200.json"
    "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-fresh-200-v2.json"
    "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-fresh-200-v3.json"
    "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-fresh-200-v4.json"
    "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
    "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/dev-120.json"
]
const OUT: OutPath = "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-fresh-139-v5.json"
const SIZE: Size = 139
const SQL: Query = "select json_agg(row_to_json(t)) from (select d.uri, d.questions_text from documents d where d.questions_text is not null and d.questions_text <> '' and length(d.content) > 1500 and d.uri not like '%/docs/answers/%' and d.uri not like '%/evals/%' and exists (select 1 from chunks c where c.doc_id = d.id and c.embed_model = 'qwen3-embedding-8b') order by random()) t;"

def main []: nothing -> nothing {
    if ($OUT | path exists) {
        error make {msg: $"frozen verifier already exists: ($OUT)"}
    }
    let used: Uris = ($SUITES | each {|suite| open --raw $suite | from json | get cases.uri} | flatten | uniq)
    log-step $"fresh v5: ($used | length) URIs already spent, sampling disjoint"
    let raw: RawJson = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $SQL | str trim)
    let sampled: Samples = ($raw | from json)
    let samples: Samples = ($sampled | where {|sample| $sample.uri not-in $used and ($sample.uri | path exists)} | first $SIZE)
    if ($samples | length) != $SIZE {
        error make {msg: $"expected ($SIZE) disjoint samples, got ($samples | length)"}
    }
    let cases: Cases = ($samples | enumerate | each {|row|
        let questions: Questions = ($row.item.questions_text | lines | each {|line| $line | str trim | str trim -l -c '-' | str trim} | where {|line| ($line | str length) > 20})
        if ($questions | is-empty) {
            error make {msg: $"no cached question for ($row.item.uri)"}
        }
        {
            type: "recall"
            id: $"fresh-v5-($row.index + 1 | fill -a r -c '0' -w 3)"
            question: ($questions | first)
            uri: $row.item.uri
            needles: []
            alternateUris: []
        }
    })
    let body: Body = ({
        name: "holdout-fresh-139-v5"
        kind: "recall"
        gate: 0.0
        answerGate: 0.0
        evidenceGate: 0.0
        candidateGate: 0.0
        live: true
        description: "FROZEN fifth verifier: all 139 remaining existing documents with cached Doc2Query, sampled 2026-12-09 and disjoint from every prior holdout, production-recall and dev-120. No needles/alternates. One shot after combined dev selection."
        cases: $cases
    } | to json)
    log-step $"fresh v5: writing ($cases | length) disjoint cases to ($OUT)"
    $body | save $OUT
    print $"frozen: ($cases | length) disjoint cases -> ($OUT)"
}
