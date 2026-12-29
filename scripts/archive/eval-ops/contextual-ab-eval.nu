#!/opt/homebrew/bin/nu
# Three production-recall runs against the isolated contextual A/B database.
# The live production database is not read or written.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/contextual-ab-eval-results.json"
const PG_URL: string = "jdbc:postgresql://127.0.0.1:5433/agent_brain_context_ab"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>
type EvalRun = record<run: int, exitCode: int, runId: string, target: int, total: int, support5: int, evidenceChecked: int, p50Ms: int, p95Ms: int, gate: float, ok: bool>

def run-eval [run: int]: nothing -> EvalRun {
    let completed: CompletedProcess = (do { ^$BIN eval --suite production-recall } | complete)
    let report: record = ($completed.stdout | from json)
    {
        run: $run
        exitCode: $completed.exit_code
        runId: $report.runId
        target: $report.passed
        total: $report.total
        support5: $report.metrics.evidenceSupported
        evidenceChecked: $report.metrics.evidenceChecked
        p50Ms: $report.metrics.p50Ms
        p95Ms: $report.metrics.p95Ms
        gate: $report.gate
        ok: $report.ok
    }
}

def main []: nothing -> nothing {
    $env.AB_PG_URL = $PG_URL
    $env.AB_MEMORY_WORKER = "false"
    let runs: list<EvalRun> = (1..3 | each {|run| run-eval $run })
    let targets: list<int> = ($runs | get target | sort)
    let summary: record = {
        medianTarget: ($targets | get 1)
        minimumSupport5: ($runs | get support5 | math min)
        maximumP95Ms: ($runs | get p95Ms | math max)
        gates: ($runs | get gate | uniq)
    }
    {completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), runs: $runs, summary: $summary}
        | to json
        | save --force $RESULT
    print ({runs: $runs, summary: $summary} | to json)
}
