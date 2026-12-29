#!/opt/homebrew/bin/nu
# Three live production-recall runs reporting the canonical gate, multi-URI
# answer@5, candidate-exact@50, candidate-evidence@50 and the new 0.85 gate.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/multiuri-eval-results.json"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>
type EvalRun = record<run: int, exitCode: int, runId: string, target: int, support5: int, answer5: int, candidateExact50: int, candidateEvidence50: int, candidateGate: float, candidateOk: bool, p50Ms: int, p95Ms: int, gate: float, total: int>

def run-eval [run: int]: nothing -> EvalRun {
    let completed: CompletedProcess = (do { ^$BIN eval --suite production-recall } | complete)
    let report: record = ($completed.stdout | from json)
    {
        run: $run
        exitCode: $completed.exit_code
        runId: $report.runId
        target: $report.passed
        support5: $report.metrics.evidenceSupported
        answer5: $report.metrics.answerSupportedAt5
        candidateExact50: $report.metrics.candidateTargetAt50
        candidateEvidence50: $report.metrics.candidateEvidenceAt50
        candidateGate: $report.candidateGate
        candidateOk: $report.candidateOk
        p50Ms: $report.metrics.p50Ms
        p95Ms: $report.metrics.p95Ms
        gate: $report.gate
        total: $report.total
    }
}

def main []: nothing -> nothing {
    let runs: list<EvalRun> = (1..3 | each {|run| run-eval $run })
    let targets: list<int> = ($runs | get target | sort)
    let evidences: list<int> = ($runs | get candidateEvidence50 | sort)
    let summary: record = {
        medianTarget: ($targets | get 1)
        minimumAnswer5: ($runs | get answer5 | math min)
        medianCandidateExact50: (($runs | get candidateExact50 | sort) | get 1)
        medianCandidateEvidence50: ($evidences | get 1)
        candidateGate: ($runs | get candidateGate | uniq)
        candidateGatesPassed: ($runs | get candidateOk | all {|value| $value })
        maximumP95Ms: ($runs | get p95Ms | math max)
        canonicalGates: ($runs | get gate | uniq)
    }
    {completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), runs: $runs, summary: $summary}
        | to json
        | save --force $RESULT
    print ({runs: $runs, summary: $summary} | to json)
}
