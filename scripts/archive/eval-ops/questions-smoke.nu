#!/Users/lattenero/.local/bin/nu-nightly
# One-document smoke test for Doc2Query: real judge, real embedding provider,
# scratch database. It proves generation, caching and the card surface before
# the full corpus reindex spends thousands of calls.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const DOC: string = "/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/rag/DocQuestions.kt"

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_PG_URL = "jdbc:postgresql://127.0.0.1:5433/agent_brain_questions_smoke"
    $env.AB_EMBED_PROVIDER = "opencode"
    $env.AB_OPENCODE_BASE_URL = "https://opencode.ai/inference/go/openai/v1"
    $env.AB_OPENCODE_MODEL = "qwen3-embedding-8b"
    $env.AB_EMBED_DIM = "4096"
    $env.AB_CHAT_PROVIDER = "openai"
    $env.AB_CHAT_BASE_URL = "https://opencode.ai/zen/go/v1"
    $env.AB_CHAT_MODEL = "deepseek-v4.1-flash"
    $env.AB_JUDGE_PROVIDER = "openai"
    $env.AB_JUDGE_BASE_URL = "https://opencode.ai/zen/go/v1"
    $env.AB_JUDGE_MODEL = "deepseek-v4.1-flash"
    $env.AB_RAG_CONTEXT = "false"
    $env.AB_RAG_QUESTIONS = "true"
    $env.AB_RAG_CONTEXT_CONCURRENCY = "1"
    $env.AB_MEMORY_WORKER = "false"
    ^$BIN index --force $DOC
    print $"index exit: ($env.LAST_EXIT_CODE)"
}
