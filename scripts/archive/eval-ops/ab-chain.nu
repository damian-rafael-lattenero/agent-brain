#!/Users/lattenero/.local/bin/nu-nightly
# The A/B after the opencode rename and the reverted baseline: baseline 3 runs,
# then the relaxed arm 3 runs. Receipts are files; the notifier reads them.
type Completed = record<exit_code: int, stdout: string, stderr: string>
const WS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const RECEIPT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/rag-ab-pipeline.json"

def main []: nothing -> nothing {
    print "baseline arm (3 runs, installed binary)"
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
