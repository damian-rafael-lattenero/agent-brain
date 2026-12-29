#!/opt/homebrew/bin/nu
# Fresh 4096-dim Qwen3 A/B index. Each CLI leg inherits stdout/stderr so the
# per-document logback events stream to launchd's log files as they happen.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/go-qwen-reindex-result.json"
const PG_URL: string = "jdbc:postgresql://127.0.0.1:5433/agent_brain_go_qwen"
const BASE: string = "https://opencode.ai/inference/go/openai/v1"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

type IndexLeg = record<name: string, args: list<string>>
type LegResult = record<leg: string, exit_code: int, seconds: int>

def run-leg [leg: IndexLeg]: nothing -> LegResult {
    print $"==> ($leg.name): starting"
    let started: datetime = (date now)
    let exitCode: int = try {
        ^$BIN ...$leg.args
        0
    } catch {|error|
        print $"==> ($leg.name): FAILED — ($error.msg)"
        ($env.LAST_EXIT_CODE? | default 1)
    }
    let seconds: int = (((date now) - $started) / 1sec | into int)
    print $"==> ($leg.name): exit ($exitCode) in ($seconds)s"
    {leg: $leg.name, exit_code: $exitCode, seconds: $seconds}
}

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_PG_URL = $PG_URL
    $env.AB_EMBED_PROVIDER = "opencode"
    $env.AB_OPENCODE_BASE_URL = $BASE
    $env.AB_OPENCODE_MODEL = "qwen3-embedding-8b"
    $env.AB_EMBED_DIM = "4096"
    $env.AB_EMBED_BATCH = "32"
    $env.AB_EMBED_CONCURRENCY = "2"
    $env.AB_CHAT_PROVIDER = "openai"
    $env.AB_CHAT_BASE_URL = $BASE
    $env.AB_CHAT_MODEL = "deepseek-v4.1-flash"
    $env.AB_JUDGE_PROVIDER = "openai"
    $env.AB_JUDGE_BASE_URL = $BASE
    $env.AB_JUDGE_MODEL = "deepseek-v4.1-flash"
    $env.AB_RAG_CONTEXT = "false"
    $env.AB_MEMORY_WORKER = "false"
    let code_ext: string = "**/*.{txt,rst,adoc,kt,kts,java,py,sql,yml,yaml,toml,json,sh,mjs,js,ts,tex,cfg,ini,properties,gradle,nu}"
    let legs: list<IndexLeg> = [
        {
            name: "code"
            args: [
                "index" "--force" "--repo-prune"
                $"/Users/lattenero/Projects/agent-brain/($code_ext)"
                $"/Users/lattenero/Projects/kap/($code_ext)"
                $"/Users/lattenero/Projects/bot/($code_ext)"
                $"/Users/lattenero/Projects/zcode-bot-kotlin/($code_ext)"
                $"/Users/lattenero/Projects/nushell-fp/($code_ext)"
                $"/Users/lattenero/Scripts/($code_ext)"
            ]
        }
    ]
    let results: list<LegResult> = ($legs | each {|leg| run-leg $leg })
    let failed: int = ($results | where {|result| $result.exit_code != 0 } | length)
    {completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), failed: $failed, legs: $results}
        | to json
        | save --force $RESULT
    print ($results | table)
    if $failed > 0 { exit 1 }
}
