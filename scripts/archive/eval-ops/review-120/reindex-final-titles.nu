#!/Users/lattenero/.local/bin/nu-nightly
# long: apply the merged documentation titles to the live index.
# aliases: strict

use /Users/lattenero/Scripts/lib/log.nu [log-step]

type FilePath = path
type Uri = string
type Uris = list<Uri>
type Query = string
type ApiKey = string
type Body = string
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
type Corpus = record<documents: int, chunks: int, maxChunk: int, lastIndex: string, fingerprint: string>

const BIN: FilePath = "/Users/lattenero/Projects/.worktrees/agent-brain-rag-combined-ltr/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const OUT_DIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const INDEX_REPORT: FilePath = ($OUT_DIR | path join "final-title-index.json")
const RECEIPT: FilePath = ($OUT_DIR | path join "final-title-receipt.json")
const CORPUS_SQL: Query = "select json_build_object('documents', (select count(*) from documents), 'chunks', (select count(*) from chunks), 'maxChunk', (select max(id) from chunks), 'lastIndex', (select max(updated_at) from documents), 'fingerprint', md5((select count(*) from documents)::text || ':' || (select count(*) from chunks)::text || ':' || (select max(id) from chunks)::text || ':' || (select max(updated_at) from documents)::text));"
const DOCS: Uris = [
    "/Users/lattenero/Projects/agent-brain/docs/answers/embedding-breaker.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/free-forgetful-isomorphism.md"
    "/Users/lattenero/Projects/agent-brain/docs/observability.md"
    "/Users/lattenero/Projects/agent-brain/docs/probe-rerank-crossencoder.md"
    "/Users/lattenero/Projects/agent-brain/docs/answer-confidence-floor.md"
]

def main []: nothing -> nothing {
    if ($RECEIPT | path exists) {
        error make {msg: $"title receipt already exists: ($RECEIPT)"}
    }
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_RAG_QUESTIONS = "true"
    log-step $"final titles: force-indexing ($DOCS | length) merged documents"
    let run: ShellRun = (^$BIN index ...$DOCS --force | complete)
    $run.stdout | save --force $INDEX_REPORT
    if $run.exit_code != 0 {
        error make {msg: $"title reindex failed with exit ($run.exit_code): ($run.stderr)"}
    }
    let corpus: Corpus = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $CORPUS_SQL | str trim | from json)
    let body: Body = ({ indexReport: $INDEX_REPORT, corpus: $corpus, docs: ($DOCS | length) } | to json)
    log-step $"final titles: writing receipt ($RECEIPT)"
    $body | save $RECEIPT
    print $"titles indexed for ($DOCS | length) docs; corpus ($corpus.fingerprint)"
}
