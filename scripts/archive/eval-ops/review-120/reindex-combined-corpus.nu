#!/Users/lattenero/.local/bin/nu-nightly
# long: reindex changed docs and generate Doc2Query questions for the fresh-v5 pool.
# aliases: strict

use /Users/lattenero/Scripts/lib/log.nu [log-step]

type FilePath = path
type Uri = string
type Uris = list<Uri>
type RawJson = string
type Body = string
type Query = string
type ExitCode = int
type ApiKey = string
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
type Corpus = record<documents: int, chunks: int, maxChunk: int, lastIndex: string, fingerprint: string>

const BIN: FilePath = "/Users/lattenero/Projects/.worktrees/agent-brain-rag-combined-ltr/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const OUT_DIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const INDEX_REPORT: FilePath = ($OUT_DIR | path join "combined-index-report.json")
const RECEIPT: FilePath = ($OUT_DIR | path join "combined-corpus-receipt.json")
const MISSING_SQL: Query = "select json_agg(uri) from (select uri from documents where (questions_text is null or questions_text = '') and length(content) > 1500 and uri not like '%/docs/answers/%' and uri not like '%/evals/%' and exists (select 1 from chunks c where c.doc_id = documents.id and c.embed_model = 'qwen3-embedding-8b') order by uri) t;"
const CORPUS_SQL: Query = "select json_build_object('documents', (select count(*) from documents), 'chunks', (select count(*) from chunks), 'maxChunk', (select max(id) from chunks), 'lastIndex', (select max(updated_at) from documents), 'fingerprint', md5((select count(*) from documents)::text || ':' || (select count(*) from chunks)::text || ':' || (select max(id) from chunks)::text || ':' || (select max(updated_at) from documents)::text));"
const CHANGED: Uris = [
    "/Users/lattenero/Projects/agent-brain/docs/answers/embedding-breaker.md"
    "/Users/lattenero/Projects/agent-brain/docs/answers/free-forgetful-isomorphism.md"
    "/Users/lattenero/Projects/agent-brain/docs/observability.md"
    "/Users/lattenero/Projects/agent-brain/docs/probe-rerank-crossencoder.md"
    "/Users/lattenero/Projects/agent-brain/docs/answer-confidence-floor.md"
]

def main []: nothing -> nothing {
    if ($RECEIPT | path exists) {
        error make {msg: $"combined corpus receipt already exists: ($RECEIPT)"}
    }
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_RAG_QUESTIONS = "true"
    let raw: RawJson = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $MISSING_SQL | str trim)
    let missing: Uris = ($raw | from json)
    let globs: Uris = (($missing ++ $CHANGED) | uniq)
    log-step $"combined corpus: ($globs | length) docs to force-index with Doc2Query"
    let run: ShellRun = (^$BIN index ...$globs --force | complete)
    $run.stdout | save --force $INDEX_REPORT
    if $run.exit_code != 0 {
        error make {msg: $"combined index failed with exit ($run.exit_code): ($run.stderr)"}
    }
    let corpus: Corpus = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -At -c $CORPUS_SQL | str trim | from json)
    let body: Body = ({
        indexReport: $INDEX_REPORT
        corpus: $corpus
        requestedDocs: ($globs | length)
    } | to json)
    log-step $"combined corpus: writing receipt ($RECEIPT)"
    $body | save $RECEIPT
    print $"indexed ($globs | length) documents; corpus ($corpus.fingerprint)"
}
