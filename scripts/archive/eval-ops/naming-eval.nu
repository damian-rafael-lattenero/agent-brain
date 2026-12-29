#!/usr/bin/env nu

const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const ROOT: string = "/Users/lattenero/Projects/agent-brain"
const WS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/naming-eval.json"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>
type NamingRun = record<suite: string, exitCode: int, runId: string, passed: int, total: int, p50Ms: int, p95Ms: int, cases: list<record>>

def run-eval [suite: string]: nothing -> NamingRun {
    let name: string = ($suite | path basename | str replace ".json" "")
    let outDir: string = $"($WS)/($name)"
    mkdir $outDir
    let suitePath: string = $"($ROOT)/evals/suites/($suite)"
    let args: list<string> = ["eval", "--suite", $suitePath, "--out", $outDir]
    let completed: CompletedProcess = (do { ^$BIN ...$args } | complete)
    if ($completed.stdout | is-empty) {
        print $completed.stderr
        error make {msg: $"($name) wrote no report (exit ($completed.exit_code))"}
    }
    let report: record = ($completed.stdout | from json)
    {
        suite: $name
        exitCode: $completed.exit_code
        runId: $report.runId
        passed: $report.passed
        total: $report.total
        p50Ms: $report.metrics.p50Ms
        p95Ms: $report.metrics.p95Ms
        cases: ($report.cases | select id ok rank answerRank evidenceCandidateRank candidateRank citedUris answer failure)
    }
}

def main []: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    cd $ROOT
    mut runs: list<NamingRun> = []
    for suite in ["naming-recall.json", "naming-answer.json"] {
        print $"==> ($suite): started"
        let result: NamingRun = (run-eval $suite)
        $runs = ($runs | append $result)
        {updatedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), runs: $runs}
            | to json | save --force $RESULT
        print $"==> ($result.suite): ($result.passed)/($result.total), p95 ($result.p95Ms)ms"
    }
    print ($runs | select suite exitCode passed total p50Ms p95Ms | table)
    print $"RECEIPT ($RESULT)"
}
