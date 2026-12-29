#!/Users/lattenero/.local/bin/nu-nightly
# Build a frozen 150-case held-out recall suite from cached Doc2Query questions.
# The questions existed before this evaluation. No answer docs, no eval files,
# no manual needles or alternates, and no corpus edits after sampling.

type Sample = record<uri: string, questions_text: string>
type HoldoutCase = record<type: string, id: string, question: string, uri: string, needles: list<string>, alternateUris: list<string>>

const OUT: path = "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150.json"
const SQL: string = "select json_agg(row_to_json(t)) from (select d.uri, d.questions_text from documents d where d.questions_text is not null and d.questions_text <> '' and length(d.content) > 1500 and d.uri not like '%/docs/answers/%' and d.uri not like '%/evals/%' and exists (select 1 from chunks c where c.doc_id = d.id and c.embed_model = 'qwen3-embedding-8b') order by random() limit 150) t;"

def main []: nothing -> nothing {
    let raw: string = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $SQL | str trim)
    let samples: list<Sample> = ($raw | from json)
    if ($samples | length) != 150 {
        error make {msg: $"expected 150 samples, got ($samples | length)"}
    }
    let cases: list<HoldoutCase> = ($samples | enumerate | each {|row|
        let questions: list<string> = ($row.item.questions_text | lines | each {|line| $line | str trim | str replace --regex '^[-*]\\s+' ''} | where {|line| ($line | str length) > 20})
        if ($questions | is-empty) {
            error make {msg: $"no cached question for ($row.item.uri)"}
        }
        {
            type: "recall"
            id: $"holdout-($row.index + 1 | fill -a r -c '0' -w 3)"
            question: ($questions | first)
            uri: $row.item.uri
            needles: []
            alternateUris: []
        }
    })
    {
        name: "holdout-150"
        kind: "recall"
        gate: 0.0
        answerGate: 0.0
        evidenceGate: 0.0
        candidateGate: 0.0
        live: true
        description: "FROZEN held-out generalization probe, sampled 2026-12-05 from cached Doc2Query questions that predated this evaluation. Excludes docs/answers and eval files. No needles or accepted alternates were curated. Gates are zero because this suite diagnoses; it does not ship a product gate. Do not edit the corpus or labels in response to its misses."
        cases: $cases
    } | to json | save --force $OUT
    print $"frozen: ($cases | length) cases -> ($OUT)"
}
