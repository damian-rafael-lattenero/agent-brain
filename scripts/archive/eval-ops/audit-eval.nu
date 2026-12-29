#!/Users/lattenero/.local/bin/nu-nightly
# One production-recall run for the label audit: the full JSON artifact lands
# in the audit out dir, no flags, no overrides — the same path the product uses.
type Completed = record<exit_code: int, stdout: string, stderr: string>
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const OUT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/evals-audit"

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    cd /Users/lattenero/Projects/agent-brain
    ^mkdir -p $OUT
    let r: Completed = (do { ^$BIN eval --suite production-recall --out $OUT } | complete)
    print $"exit: ($r.exit_code)"
    if $r.exit_code != 0 { print ($r.stderr | ^tail -n 10); exit 1 }
    let report: record = ($r.stdout | from json)
    print $"total ($report.total) · target ($report.passed) · p95 ($report.metrics.p95Ms)ms"
}
