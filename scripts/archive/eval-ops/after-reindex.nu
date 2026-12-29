#!/Users/lattenero/.local/bin/nu-nightly
# After the questions-off reindex: measure both arms, baseline then relaxed.
# A running reindex means wait for its last-leg log event; a finished one
# means its result file is the receipt. No sleep loop, no guessed duration.
type Completed = record<exit_code: int, stdout: string, stderr: string>
const WS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const LOG: string = "/Users/lattenero/Library/Logs/agent-brain-questions-index.log"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/questions-reindex-result.json"
const RECEIPT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/rag-ab-pipeline.json"
const RG: string = "/Applications/ZCode.app/Contents/Resources/tools/ripgrep/rg"

def reindex-running []: nothing -> bool {
    let line: string = (^launchctl list | ^$RG "brain-questions-index" | str trim)
    if ($line | is-empty) { return false }
    not ($line | str starts-with "-")
}

def wait-for-reindex []: nothing -> nothing {
    if (reindex-running) {
        ^tail -f -n 0 $LOG | ^$RG -m 1 "nushell-fp-md: exit" | ignore
        return
    }
    if not ($RESULT | path exists) {
        error make {msg: "the reindex job is not running and left no result file"}
    }
}

def main []: nothing -> nothing {
    print "waiting for the reindex to finish"
    wait-for-reindex
    print "reindex finished; baseline arm (3 runs, installed binary)"
    let baseline: Completed = (do { ^/opt/homebrew/bin/nu $"($WS)/production-eval3.nu" } | complete)
    print $"baseline exit: ($baseline.exit_code)"
    print "relaxed arm (3 runs via Gradle run)"
    let relaxed: Completed = (do { ^/opt/homebrew/bin/nu $"($WS)/ab-eval.nu" relaxed --relaxed } | complete)
    print $"relaxed exit: ($relaxed.exit_code)"
    {
        completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z")
        baselineExit: $baseline.exit_code
        relaxedExit: $relaxed.exit_code
    } | to json | save --force $RECEIPT
    print "PIPELINE COMPLETE"
}
