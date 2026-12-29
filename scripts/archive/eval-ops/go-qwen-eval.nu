#!/opt/homebrew/bin/nu
# Three live production-recall runs against the isolated Qwen3/DeepSeek A/B.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/go-qwen-eval-results.json"
const PROGRESS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/go-qwen-eval-progress.json"
const PG_URL: string = "jdbc:postgresql://127.0.0.1:5433/agent_brain_go_qwen"
const BASE: string = "https://opencode.ai/inference/go/openai/v1"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

type CompletedProcess = record<exit_code: int, stdout: string, stderr: string>
type EvalRun = record<run: int, exitCode: int, runId: string, target: int, support5: int, answer5: int, candidateExact50: int, candidateEvidence50: int, candidateOk: bool, p50Ms: int, p95Ms: int, total: int>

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
    $env.AB_PG_URL = $PG_URL
    $env.AB_EMBED_PROVIDER = "opencode"
    $env.AB_OPENCODE_BASE_URL = $BASE
    $env.AB_OPENCODE_MODEL = "qwen3-embedding-8b"
    $env.AB_EMBED_DIM = "4096"
    $env.AB_CHAT_PROVIDER = "openai"
    $env.AB_CHAT_BASE_URL = $BASE
    $env.AB_CHAT_MODEL = "deepseek-v4.1-flash"
    $env.AB_JUDGE_PROVIDER = "openai"
    $env.AB_JUDGE_BASE_URL = $BASE
    $env.AB_JUDGE_MODEL = "deepseek-v4.1-flash"
    $env.AB_MEMORY_WORKER = "false"
    mut runs: list<EvalRun> = []
    for run in 1..3 {
        print $"==> eval ($run)/3: started"
        let result: EvalRun = (run-eval $run)
        $runs = ($runs | append $result)
        {updatedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), runs: $runs}
            | to json
            | save --force $PROGRESS
        print $"==> eval ($run)/3: target ($result.target)/41 · support ($result.support5)/41 · candidate evidence ($result.candidateEvidence50)/41 · p95 ($result.p95Ms)ms"
    }
    let targets: list<int> = ($runs | get target | sort)
    let evidences: list<int> = ($runs | get candidateEvidence50 | sort)
    {
        completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z")
        runs: $runs
        summary: {
            medianTarget: ($targets | get 1)
            minimumAnswer5: ($runs | get answer5 | math min)
            medianCandidateExact50: (($runs | get candidateExact50 | sort) | get 1)
            medianCandidateEvidence50: ($evidences | get 1)
            candidateGatesPassed: ($runs | get candidateOk | all {|value| $value })
            maximumP95Ms: ($runs | get p95Ms | math max)
        }
    } | to json | save --force $RESULT
    print "COMPLETE"
}
