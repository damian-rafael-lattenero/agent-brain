#!/usr/bin/env nu

# Three production-recall runs for the document-lexical leg. Each run uses the
# existing control-eval harness, keeps its full report under its own label, and
# appends a typed receipt. No concurrency: live provider variance is measured,
# not amplified. Every step logs what it is doing.

const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const CONTROL: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/control-eval.nu"
const WS: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/document-leg-eval.json"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

type EvalRun = record<label: string, runId: string, target: int, answer5: int, evidence5: int, candidateEvidence50: int, p50Ms: int, p95Ms: int, total: int>
type EvalRuns = list<EvalRun>
type Completed = record<exit_code: int, stdout: string, stderr: string>
type Summary = record<medianTarget: int, medianAnswer5: int, medianEvidence5: int, medianCandidateEvidence50: int, maximumP95Ms: int>
type Result = record<runs: EvalRuns, summary: Summary>

def median [values: list<int>]: nothing -> int {
    $values | sort | get 1
}

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    cd /Users/lattenero/Projects/agent-brain
    print "[setup] applying pending migrations"
    let migration: Completed = (do { ^$BIN migrate } | complete)
    print $migration.stdout
    if $migration.exit_code != 0 {
        print $migration.stderr
        error make {msg: $"migration failed with exit ($migration.exit_code)"}
    }

    mut runs: EvalRuns = []
    for run in 1..3 {
        let label: string = $"document-leg-($run)"
        print $"[run ($run)/3] starting ($label)"
        let completed: Completed = (do { ^nu $CONTROL $BIN $label } | complete)
        print $completed.stdout
        if $completed.exit_code != 0 {
            print $completed.stderr
            error make {msg: $"($label) failed with exit ($completed.exit_code)"}
        }
        let receipt: EvalRun = (open --raw ($WS | path join $"($label).json") | from json)
        $runs = ($runs | append $receipt)
        {runs: $runs} | to json | save --force ($WS | path join "document-leg-progress.json")
        print $"[run ($run)/3] target ($receipt.target)/($receipt.total), answer ($receipt.answer5), evidence ($receipt.evidence5), p95 ($receipt.p95Ms)ms"
    }
    let summary: Summary = {
        medianTarget: (median ($runs | get target)),
        medianAnswer5: (median ($runs | get answer5)),
        medianEvidence5: (median ($runs | get evidence5)),
        medianCandidateEvidence50: (median ($runs | get candidateEvidence50)),
        maximumP95Ms: ($runs | get p95Ms | math max),
    }
    let result: Result = {runs: $runs, summary: $summary}
    $result | to json | save --force $RESULT
    print "[done] summary"
    print ($summary | to json)
}
