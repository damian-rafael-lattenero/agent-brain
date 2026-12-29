#!/usr/bin/env nu

const ROOT: string = "/Users/lattenero/Projects/agent-brain"
const SUITE: string = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const WS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>

def main [bin: string, label: string, suite: string = $SUITE, depth: int = 0]: nothing -> nothing {
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    if $depth > 0 {
        $env.AB_RAG_RETRIEVAL_DEPTH = ($depth | into string)
    }
    cd $ROOT
    let outDir: string = $"($WS)/($label)"
    mkdir $outDir
    let args: list<string> = ["eval", "--suite", $suite, "--out", $outDir]
    let completed: CompletedProcess = (do { ^$bin ...$args } | complete)
    if ($completed.stdout | is-empty) {
        print $completed.stderr
        error make {msg: $"($label) wrote no report (exit ($completed.exit_code))"}
    }
    let report: record = ($completed.stdout | from json)
    let receipt: record = {
        label: $label
        runId: $report.runId
        target: $report.passed
        answer5: $report.metrics.answerSupportedAt5
        evidence5: $report.metrics.evidenceSupported
        candidateEvidence50: $report.metrics.candidateEvidenceAt50
        p50Ms: $report.metrics.p50Ms
        p95Ms: $report.metrics.p95Ms
        total: $report.total
    }
    $receipt | to json | save --force $"($WS)/($label).json"
    print $receipt
}
