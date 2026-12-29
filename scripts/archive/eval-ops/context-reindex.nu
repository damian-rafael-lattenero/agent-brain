#!/Users/lattenero/.local/bin/nu-nightly
# Contextual-retrieval A/B: force-reindex the live Qwen corpus with one
# judge-written context per document. The globs are the exact source strings the
# live database reports, one leg per source, so --repo-prune applies only to
# repository roots. No sleeps: each leg waits on its own process exit.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/context-reindex-result.json"
const EVAL: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/production-eval3.nu"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

type Leg = record<name: string, prune: bool, glob: string>
type LegResult = record<leg: string, exit_code: int, seconds: int>

def run-leg [leg: Leg]: nothing -> LegResult {
    print $"==> ($leg.name): starting"
    let started: datetime = (date now)
    let exitCode: int = (try {
        if $leg.prune {
            ^$BIN index --force --repo-prune $leg.glob
        } else {
            ^$BIN index --force $leg.glob
        }
        $env.LAST_EXIT_CODE
    } catch {|error|
        print $"==> ($leg.name): FAILED - ($error.msg)"
        1
    })
    let seconds: int = (((date now) - $started) / 1sec | into int)
    print $"==> ($leg.name): exit ($exitCode) in ($seconds)s"
    {leg: $leg.name, exit_code: $exitCode, seconds: $seconds}
}

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_PG_URL = "jdbc:postgresql://127.0.0.1:5433/agent_brain_go_qwen"
    $env.AB_EMBED_PROVIDER = "opencode"
    $env.AB_OPENCODE_BASE_URL = "https://opencode.ai/inference/go/openai/v1"
    $env.AB_OPENCODE_MODEL = "qwen3-embedding-8b"
    $env.AB_EMBED_DIM = "4096"
    $env.AB_EMBED_BATCH = "32"
    $env.AB_EMBED_CONCURRENCY = "2"
    $env.AB_CHAT_PROVIDER = "openai"
    $env.AB_CHAT_BASE_URL = "https://opencode.ai/zen/go/v1"
    $env.AB_CHAT_MODEL = "deepseek-v4.1-flash"
    $env.AB_JUDGE_PROVIDER = "openai"
    $env.AB_JUDGE_BASE_URL = "https://opencode.ai/zen/go/v1"
    $env.AB_JUDGE_MODEL = "deepseek-v4.1-flash"
    $env.AB_RAG_CONTEXT = "true"
    # measured: four in flight (about 73 calls/min) tripped the provider's 429;
    # two in flight under a 24/min admission gate stays well below it
    $env.AB_RAG_CONTEXT_CONCURRENCY = "2"
    $env.AB_RAG_CONTEXT_PER_MINUTE = "24"
    $env.AB_INDEX_DOC_CONCURRENCY = "2"
    $env.AB_MEMORY_WORKER = "false"

    let wide: string = "{adoc,cfg,gradle,ini,java,js,json,kt,kts,md,mjs,properties,py,rst,sh,sql,tex,toml,ts,txt,yaml,yml}"
    let code: string = "{txt,rst,adoc,kt,kts,java,py,sql,yml,yaml,toml,json,sh,mjs,js,ts,tex,cfg,ini,properties,gradle,nu}"
    let legs: list<Leg> = [
        {name: "nushell-official-commands", prune: false, glob: "/Users/lattenero/Projects/nushell-kb/official/commands/**/*.md"}
        {name: "kotlin-official-docs", prune: false, glob: "/Users/lattenero/Projects/kotlin-kb/official/docs/**/*.md"}
        {name: "agent-brain-wide", prune: true, glob: $"/Users/lattenero/Projects/agent-brain/**/*.($wide)"}
        {name: "zcode-bot-wide", prune: true, glob: $"/Users/lattenero/Projects/zcode-bot-kotlin/**/*.($wide)"}
        {name: "kap-wide", prune: true, glob: $"/Users/lattenero/Projects/kap/**/*.($wide)"}
        {name: "bot-wide", prune: true, glob: $"/Users/lattenero/Projects/bot/**/*.($wide)"}
        {name: "nushell-official-book", prune: false, glob: "/Users/lattenero/Projects/nushell-kb/official/book/**/*.md"}
        {name: "scripts-nu", prune: false, glob: "/Users/lattenero/Scripts/**/*.nu"}
        {name: "nushell-official-lang-guide", prune: false, glob: "/Users/lattenero/Projects/nushell-kb/official/lang-guide/**/*.md"}
        {name: "nushell-notes", prune: false, glob: "/Users/lattenero/Projects/nushell-kb/notes/**/*.md"}
        {name: "theory-milewski", prune: false, glob: "/Users/lattenero/Projects/theory-kb/official/milewski-ctfp/english/**/*.md"}
        {name: "fp-notes", prune: false, glob: "/Users/lattenero/Projects/fp-kb/notes/**/*.md"}
        {name: "haskell-concepts", prune: false, glob: "/Users/lattenero/Projects/haskell-kb/notes/concepts/*.md"}
        {name: "nushell-fp-nu", prune: false, glob: "/Users/lattenero/Scripts/nushell-fp/**/*.nu"}
        {name: "theory-notes", prune: false, glob: "/Users/lattenero/Projects/theory-kb/notes/category-theory/*.md"}
        {name: "zcode-bot-code", prune: true, glob: $"/Users/lattenero/Projects/zcode-bot-kotlin/**/*.($code)"}
        {name: "agent-brain-code", prune: true, glob: $"/Users/lattenero/Projects/agent-brain/**/*.($code)"}
        {name: "nushell-official-cookbook", prune: false, glob: "/Users/lattenero/Projects/nushell-kb/official/cookbook/**/*.md"}
        {name: "haskell-lyah", prune: false, glob: "/Users/lattenero/Projects/haskell-kb/official/lyah/source_md/*.md"}
        {name: "agent-brain-scripts", prune: false, glob: "/Users/lattenero/Projects/agent-brain/scripts/*.nu"}
        {name: "zcode-scripts", prune: false, glob: "/Users/lattenero/Projects/ZCode/scripts/*.nu"}
        {name: "kotlin-notes", prune: false, glob: "/Users/lattenero/Projects/kotlin-kb/notes/**/*.md"}
        {name: "scripts-code", prune: false, glob: $"/Users/lattenero/Scripts/**/*.($code)"}
        {name: "bot-code", prune: true, glob: $"/Users/lattenero/Projects/bot/**/*.($code)"}
        {name: "kap-code", prune: true, glob: $"/Users/lattenero/Projects/kap/**/*.($code)"}
        {name: "haskell-typeclassopedia", prune: false, glob: "/Users/lattenero/Projects/haskell-kb/official/typeclassopedia/*.md"}
        {name: "nushell-fp-md", prune: false, glob: "/Users/lattenero/Scripts/nushell-fp/**/*.md"}
    ]
    let results: list<LegResult> = ($legs | each {|leg| run-leg $leg })
    let failed: int = ($results | where {|result| $result.exit_code != 0 } | length)
    let evalExit: int = if $failed == 0 {
        print "==> production-eval3: starting"
        ^/Users/lattenero/.local/bin/nu-nightly $EVAL
        $env.LAST_EXIT_CODE
    } else {
        1
    }
    {
        completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z")
        failed: $failed
        evalExit: $evalExit
        legs: $results
    } | to json | save --force $RESULT
    print ($results | table)
    if $failed > 0 or $evalExit != 0 { exit 1 }
}
