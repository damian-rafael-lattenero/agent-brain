#!/opt/homebrew/bin/nu
# Smoke one reranked query and print the provider's stderr when the stage degrades.
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    cd /Users/lattenero/Projects/agent-brain
    let run: CompletedProcess = (^./gradlew :core:run -q --args 'query what governs whether a contradiction supersedes the older memory --k 5 --rerank' | complete)
    print $"exit=($run.exit_code)"
    print $run.stdout
    print ($run.stderr | str substring 0..4000)
}
