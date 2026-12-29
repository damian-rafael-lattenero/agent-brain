#!/opt/homebrew/bin/nu
# long: three live production-recall runs, ~20 minutes; run it in a fleet tab.
# Three production-recall runs on the deployed config: the product baseline.
# Rerank is enabled explicitly so the run matches the product default.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/production-eval3-rerank.json"
const PROGRESS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/production-eval3-rerank-progress.json"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>
type EvalRun = record<run: int, exitCode: int, runId: string, target: int, answer5: int, evidence5: int, candidateExact50: int, candidateEvidence50: int, answerOk: bool, evidenceOk: bool, candidateOk: bool, p50Ms: int, p95Ms: int, total: int>

def run-eval [run: int]: nothing -> EvalRun {
    let completed: CompletedProcess = (do { ^$BIN eval --suite evals/suites/production-recall.json --rerank } | complete)
    if ($completed.stdout | is-empty) {
        print ($completed.stderr | ^tail -n 15)
        error make {msg: $"eval run ($run) wrote nothing to stdout (exit ($completed.exit_code))"}
    }
    let report: record = ($completed.stdout | from json)
    {
        run: $run
        exitCode: $completed.exit_code
        runId: $report.runId
        target: $report.passed
        answer5: $report.metrics.answerSupportedAt5
        evidence5: $report.metrics.evidenceSupported
        candidateExact50: $report.metrics.candidateTargetAt50
        candidateEvidence50: $report.metrics.candidateEvidenceAt50
        answerOk: $report.answerOk
        evidenceOk: $report.evidenceOk
        candidateOk: $report.candidateOk
        p50Ms: $report.metrics.p50Ms
        p95Ms: $report.metrics.p95Ms
        total: $report.total
    }
}

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    cd /Users/lattenero/Projects/agent-brain
    mut runs: list<EvalRun> = []
    for run in 1..3 {
        print $"==> eval ($run)/3: started"
        let result: EvalRun = (run-eval $run)
        $runs = ($runs | append $result)
        {updatedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), runs: $runs}
            | to json
            | save --force $PROGRESS
        print $"==> eval ($run)/3: target ($result.target)/($result.total) · answer ($result.answer5)/($result.total) · evidence ($result.evidence5)/($result.total) · candidate evidence ($result.candidateEvidence50)/($result.total) · p95 ($result.p95Ms)ms"
    }
    let targets: list<int> = ($runs | get target | sort)
    let answers: list<int> = ($runs | get answer5 | sort)
    let evidences: list<int> = ($runs | get evidence5 | sort)
    let candidates: list<int> = ($runs | get candidateExact50 | sort)
    let candidateEvidence: list<int> = ($runs | get candidateEvidence50 | sort)
    {
        completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z")
        runs: $runs
        summary: {
            medianTarget: ($targets | get 1)
            medianAnswer5: ($answers | get 1)
            medianEvidence5: ($evidences | get 1)
            medianCandidateExact50: ($candidates | get 1)
            medianCandidateEvidence50: ($candidateEvidence | get 1)
            allProductGatesPassed: (($runs | get answerOk | all {|value| $value }) and ($runs | get evidenceOk | all {|value| $value }) and ($runs | get candidateOk | all {|value| $value }))
            maximumP95Ms: ($runs | get p95Ms | math max)
        }
    } | to json | save --force $RESULT
    print "COMPLETE"
}
