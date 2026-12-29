#!/Users/lattenero/.local/bin/nu-nightly
# One eval run with FULL output capture: the diagnosis receipt for the arms
# that exited without artifacts, and the fresh baseline on the reverted index.
type Completed = record<exit_code: int, stdout: string, stderr: string>
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const OUT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/evals-diag"

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    cd /Users/lattenero/Projects/agent-brain
    mkdir $OUT
    let r: Completed = (do {
        ^$BIN eval --suite evals/suites/production-recall.json --out $OUT
    } | complete)
    print $"exit: ($r.exit_code)"
    print "--- stdout head:"
    print ($r.stdout | str substring 0..<900)
    print "--- stderr tail:"
    print ($r.stderr | ^tail -n 15)
}
