#!/opt/homebrew/bin/nu
# Candidate diagnostic for the isolated Qwen3/DeepSeek A/B.
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/go-qwen-candidate.json"
const BASE: string = "https://opencode.ai/inference/go/openai/v1"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_PG_URL = "jdbc:postgresql://127.0.0.1:5433/agent_brain_go_qwen"
    $env.AB_EMBED_PROVIDER = "opencode"
    $env.AB_OPENCODE_BASE_URL = $BASE
    $env.AB_OPENCODE_MODEL = "qwen3-embedding-8b"
    $env.AB_EMBED_DIM = "4096"
    $env.AB_CHAT_PROVIDER = "openai"
    $env.AB_CHAT_BASE_URL = $BASE
    $env.AB_CHAT_MODEL = "deepseek-v4.1-flash"
    $env.AB_MEMORY_WORKER = "false"
    cd /Users/lattenero/Projects/agent-brain
    ^./scripts/candidate-recall.nu | save --force $RESULT
    print "COMPLETE"
}
