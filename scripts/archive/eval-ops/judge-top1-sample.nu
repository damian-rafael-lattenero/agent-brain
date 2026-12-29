#!/Users/lattenero/.local/bin/nu-nightly
# Judge whether the current top retrieved passage answers the question, even if
# the frozen canonical URI is another document. Every second non-rank-1 case
# across the three blind reports forms a fixed 100-case sample. Read-only.

type JudgeCase = record<id: string, question: string, chunkId: int>
type JudgeResult = record<id: string, verdict: string, reason: string>

const V1: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/holdout-150-report.json/latest.json"
const V2: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/holdout-150-v2-report.json/latest.json"
const V3: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/holdout-240-report.json/latest.json"
const OUT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/top1-answer-judge-100.json"
const URL: string = "https://opencode.ai/inference/go/openai/v1/chat/completions"
const KEY_FILE: path = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

def cases-from [reportPath: path]: nothing -> list<JudgeCase> {
    open --raw $reportPath | from json | get cases | each {|case|
        {
            id: $case.id
            question: $case.question
            chunkId: (($case.trace.final | first).chunkId)
            rank: ($case.rank? | default 0)
            hasTop: (($case.topUri? | default "") != "")
        }
    } | where {|case| $case.rank != 1 and $case.hasTop} | select id question chunkId
}

def main [--limit: int = 100]: nothing -> nothing {
    let allCases: list<JudgeCase> = ((cases-from $V1) ++ (cases-from $V2) ++ (cases-from $V3))
    let sample: list<JudgeCase> = ($allCases | enumerate | where {|row| ($row.index mod 2) == 0} | get item | first $limit)
    let key: string = (open --raw $KEY_FILE | str trim)
    mut results: list<JudgeResult> = []
    for row in ($sample | enumerate) {
        let case: JudgeCase = $row.item
        let sql: string = $"select content from chunks where id = ($case.chunkId);"
        let passage: string = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $sql | str trim)
        let prompt: string = $"Question: ($case.question)\n\nRetrieved passage:\n($passage)\n\nDoes this passage explicitly contain enough information to answer the question correctly, even if another document would be more canonical? Answer yes only when the answer is actually present, no when it is merely related, and unsure when the passage is insufficient or ambiguous. Return JSON with keys verdict and reason."
        let payload: record = {
            model: "deepseek-v4.1-flash"
            temperature: 0
            messages: [
                {role: "system", content: "You are a strict retrieval-answer judge. Judge only the supplied passage."}
                {role: "user", content: $prompt}
            ]
        }
        let result: JudgeResult = (try {
            let response: record = (http post --content-type application/json -H [Authorization $"Bearer ($key)" x-opencode-session $"top1-judge-($row.index + 1)"] $URL $payload)
            let content: string = ($response.choices | first).message.content
            let judged: record = ($content | from json)
            {id: $case.id, verdict: ($judged.verdict | into string), reason: ($judged.reason | into string)}
        } catch {|err| {id: $case.id, verdict: "error", reason: $err.msg}})
        $results = ($results | append $result)
        $results | to json | save --force $OUT
        print $"($row.index + 1)/($sample | length): ($case.id) = ($result.verdict)"
    }
    print ($results | group-by verdict | transpose verdict rows | each {|row| {verdict: $row.verdict, count: ($row.rows | length)}} | to json)
}
