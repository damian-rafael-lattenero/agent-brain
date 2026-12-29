#!/usr/bin/env nu

# Three live production-recall runs for ordered bounded leg fanout. Runs the
# application through Gradle :core:run, never installDist, so the live brain's
# installed jars are untouched. Reports come from each run's --out artifact.

const ROOT: path = "/Users/lattenero/Projects/agent-brain"
const WS: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const SUITE: string = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

type Completed = record<exit_code: int, stdout: string, stderr: string>
type EvalRun = record<label: string, runId: string, target: int, answer5: int, evidence5: int, candidateEvidence50: int, p50Ms: int, p95Ms: int, total: int>
type EvalRuns = list<EvalRun>
type Summary = record<medianTarget: int, medianAnswer5: int, medianEvidence5: int, medianCandidateEvidence50: int, medianP50Ms: int, medianP95Ms: int, maximumP95Ms: int>
type Result = record<runs: EvalRuns, summary: Summary>
type Metrics = record<answerSupportedAt5: int, evidenceSupported: int, candidateEvidenceAt50: int, p50Ms: int, p95Ms: int>
type Report = record<runId: string, passed: int, total: int, metrics: Metrics>

def median [values: list<int>]: nothing -> int {
    $values | sort | get 1
}

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    cd $ROOT
    mut runs: EvalRuns = []
    for run in 1..3 {
        let label: string = $"parallel-legs-($run)"
        let outDir: path = ($WS | path join $label)
        mkdir $outDir
        let evalArgs: string = "eval --suite " + $SUITE + " --out " + ($outDir | into string)
        print $"[run ($run)/3] starting ($label) through :core:run"
        let completed: Completed = (do { ^./gradlew ':core:run' $"--args=($evalArgs)" --console=plain } | complete)
        if $completed.exit_code != 0 {
            print ($completed.stderr | lines | last 30)
            error make {msg: $"($label) failed with exit ($completed.exit_code)"}
        }
        let report: Report = (open --raw ($outDir | path join "latest.json") | from json)
        let receipt: EvalRun = {
            label: $label,
            runId: $report.runId,
            target: $report.passed,
            answer5: $report.metrics.answerSupportedAt5,
            evidence5: $report.metrics.evidenceSupported,
            candidateEvidence50: $report.metrics.candidateEvidenceAt50,
            p50Ms: $report.metrics.p50Ms,
            p95Ms: $report.metrics.p95Ms,
            total: $report.total,
        }
        $runs = ($runs | append $receipt)
        {runs: $runs} | to json | save --force ($WS | path join "parallel-legs-progress.json")
        print $"[run ($run)/3] target ($receipt.target)/($receipt.total), answer ($receipt.answer5), evidence ($receipt.evidence5), p50 ($receipt.p50Ms)ms, p95 ($receipt.p95Ms)ms"
    }
    let summary: Summary = {
        medianTarget: (median ($runs | get target)),
        medianAnswer5: (median ($runs | get answer5)),
        medianEvidence5: (median ($runs | get evidence5)),
        medianCandidateEvidence50: (median ($runs | get candidateEvidence50)),
        medianP50Ms: (median ($runs | get p50Ms)),
        medianP95Ms: (median ($runs | get p95Ms)),
        maximumP95Ms: ($runs | get p95Ms | math max),
    }
    let result: Result = {runs: $runs, summary: $summary}
    $result | to json | save --force ($WS | path join "parallel-legs-eval.json")
    print "[done] summary"
    print ($summary | to json)
}
