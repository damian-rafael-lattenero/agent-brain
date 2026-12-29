#!/opt/homebrew/bin/nu
# Waits for the isolated contextual index, then measures it and writes one
# final report. Runs in Ghostty so an app restart cannot lose the batch.
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/contextual-ab-result.json"
const EVAL_SCRIPT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/contextual-ab-eval.nu"
const CANDIDATE: string = "/Users/lattenero/Projects/agent-brain/scripts/candidate-recall.nu"
const CANDIDATE_RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/contextual-ab-candidate.json"
const FINAL: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/contextual-ab-complete.json"
const PG_URL: string = "jdbc:postgresql://127.0.0.1:5433/agent_brain_context_ab"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>

use /Users/lattenero/Scripts/nushell-fp/mods/wait.nu wait-until

def main []: nothing -> nothing {
    let completed: bool = (wait-until 8hr {|| ($RESULT | path exists) } --interval 30sec)
    if not $completed { error make {msg: 'contextual index did not finish within 8 hours'} }
    let index: record = (open $RESULT)
    if $index.failed > 0 {
        {completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), status: "index_failed", index: $index}
            | to json
            | save --force $FINAL
        error make {msg: 'contextual index reported failed legs'}
    }
    let eval: CompletedProcess = (do { ^/opt/homebrew/bin/nu $EVAL_SCRIPT } | complete)
    cd /Users/lattenero/Projects/agent-brain
    $env.AB_PG_URL = $PG_URL
    $env.AB_MEMORY_WORKER = "false"
    let candidate: CompletedProcess = (do { ^$CANDIDATE } | complete)
    if $candidate.exit_code == 0 { $candidate.stdout | save --force $CANDIDATE_RESULT }
    {
        completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"),
        status: (if ($eval.exit_code == 0 and $candidate.exit_code == 0) { "complete" } else { "measurement_failed" }),
        index: {completedAt: $index.completedAt, failed: $index.failed},
        evalExitCode: $eval.exit_code,
        evalStdout: $eval.stdout,
        candidateExitCode: $candidate.exit_code,
        candidateStderr: $candidate.stderr,
    } | to json | save --force $FINAL
    print ({evalExitCode: $eval.exit_code, candidateExitCode: $candidate.exit_code} | to json)
}
