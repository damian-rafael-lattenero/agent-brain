#!/Users/lattenero/.local/bin/nu-nightly
# long: generate Doc2Query for unused existing documents so v5 can hold 200 cases.
# aliases: strict

use /Users/lattenero/Scripts/lib/log.nu [log-step]

type FilePath = path
type Uri = string
type Uris = list<Uri>
type Suites = list<path>
type RawJson = string
type Body = string
type Query = string
type ApiKey = string
type Count = int
type ShellRun = record<exit_code: int, stdout: string, stderr: string>

const BIN: FilePath = "/Users/lattenero/Projects/.worktrees/agent-brain-rag-combined-ltr/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const OUT_DIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const INDEX_REPORT: FilePath = ($OUT_DIR | path join "fresh-question-pool-index.json")
const RECEIPT: FilePath = ($OUT_DIR | path join "fresh-question-pool-receipt.json")
const TARGET: Count = 80
const EXTRA_SUITES: Suites = [
    "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
    "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/dev-120.json"
]
const MISSING_SQL: Query = "select json_agg(uri) from (select uri from documents where (questions_text is null or questions_text = '') and length(content) > 1500 and uri not like '%/docs/answers/%' and uri not like '%/evals/%' and exists (select 1 from chunks c where c.doc_id = documents.id and c.embed_model = 'qwen3-embedding-8b') order by random()) t;"

def main []: nothing -> nothing {
    if ($RECEIPT | path exists) {
        error make {msg: $"fresh question receipt already exists: ($RECEIPT)"}
    }
    let suites: Suites = (glob /Users/lattenero/Projects/agent-brain/evals/suites/holdout-*.json)
    let used: Uris = ($suites | append $EXTRA_SUITES | each {|suite| open --raw $suite | from json | get cases.uri} | flatten | uniq)
    let raw: RawJson = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $MISSING_SQL | str trim)
    let missing: Uris = ($raw | from json)
    let candidates: Uris = ($missing | where {|uri| $uri not-in $used and ($uri | path exists)} | first $TARGET)
    if ($candidates | length) < $TARGET {
        error make {msg: $"expected ($TARGET) unused existing docs, got ($candidates | length)"}
    }
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_RAG_QUESTIONS = "true"
    log-step $"fresh pool: generating questions for ($candidates | length) unused existing docs"
    let run: ShellRun = (^$BIN index ...$candidates --force | complete)
    $run.stdout | save --force $INDEX_REPORT
    if $run.exit_code != 0 {
        error make {msg: $"fresh pool index failed with exit ($run.exit_code): ($run.stderr)"}
    }
    let body: Body = ({
        indexReport: $INDEX_REPORT
        requestedDocs: ($candidates | length)
    } | to json)
    log-step $"fresh pool: writing receipt ($RECEIPT)"
    $body | save $RECEIPT
    print $"generated questions for ($candidates | length) unused existing documents"
}
