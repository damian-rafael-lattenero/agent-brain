#!/Users/lattenero/.local/bin/nu-nightly
# Run the live production-recall suite at one retrieval depth, N times, and
# print one compact JSON row per run. The provider key is read from the same
# file the service wrapper uses and is never printed.

type Case = record<id: string, ok: bool>
type Metrics = record<p50Ms: int, p95Ms: int>
type Report = record<passed: int, total: int, answerPassed: int, evidencePassed: int, candidatePassed: int, metrics: Metrics, cases: list<Case>>
type RunResult = record<stdout: string, stderr: string, exit_code: int>
type Row = record<depth: int, run: int, passed: int, total: int, answer: int, evidence: int, candidate: int, p50: int, p95: int, missed: list<string>>

const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const SUITE: string = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const OUT: string = "/Users/lattenero/Projects/agent-brain/evals/artifacts"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

def main [depth: int, runs: int]: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    for run in 1..$runs {
        let result: RunResult = (with-env {
            OPENCODE_API_KEY: $key
            JUDGE_API_KEY: $key
            AB_RAG_RETRIEVAL_DEPTH: ($depth | into string)
        } {
            ^$BIN eval --suite $SUITE --out $OUT
        } | complete)
        if $result.exit_code != 0 {
            print -e $"depth ($depth) run ($run) failed: ($result.stderr | str substring 0..300)"
            exit 1
        }
        let report: Report = ($result.stdout | from json)
        let missed: list<string> = ($report.cases | where {|c| not $c.ok } | get id)
        print ({
            depth: $depth
            run: $run
            passed: $report.passed
            total: $report.total
            answer: $report.answerPassed
            evidence: $report.evidencePassed
            candidate: $report.candidatePassed
            p50: $report.metrics.p50Ms
            p95: $report.metrics.p95Ms
            missed: $missed
        } | to json -r)
    }
}
