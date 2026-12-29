#!/Users/lattenero/.local/bin/nu-nightly
# One A/B arm, three runs, via `./gradlew :core:run` — the source tree's code,
# never a jar replaced under the running brain. The report is read from the
# arm's own artifact directory, not from Gradle's stdout. The eval's exit 1 is
# the canonical gate failing, not a crash: the artifact is the receipt.
type Completed = record<exit_code: int, stdout: string, stderr: string>
type EvalRun = record<run: int, exitCode: int, runId: string, target: int, answer5: int, evidence5: int, candidateExact50: int, candidateEvidence50: int, p50Ms: int, p95Ms: int, total: int>
const WS: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
# The installed binary, like the baseline arm: a Gradle daemon keeps the env
# it was started with, so `:core:run` can miss the keys exported here.
const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const SUITE: string = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"

def run-eval [run: int, label: string, extra: list<string>, outDir: string]: nothing -> EvalRun {
    let args: list<string> = (["eval" "--suite" $SUITE "--out" $outDir] ++ $extra)
    let completed: Completed = (do { ^$BIN ...$args } | complete)
    let latest: path = ($outDir | path join 'latest.json')
    if not ($latest | path exists) {
        print ($completed.stdout | str substring 0..<800)
        print ($completed.stderr | ^tail -n 15)
        error make {msg: $"($label) run ($run) wrote no artifact (exit ($completed.exit_code))"}
    }
    let report: record = (open --raw $latest | from json)
    {
        run: $run
        exitCode: $completed.exit_code
        runId: $report.runId
        target: $report.passed
        answer5: $report.metrics.answerSupportedAt5
        evidence5: $report.metrics.evidenceSupported
        candidateExact50: $report.metrics.candidateTargetAt50
        candidateEvidence50: $report.metrics.candidateEvidenceAt50
        p50Ms: $report.metrics.p50Ms
        p95Ms: $report.metrics.p95Ms
        total: $report.total
    }
}

def main [label: string, --relaxed]: nothing -> nothing {
    # A leading --flag is parsed as a script flag, never as a positional value:
    # declare it and rebuild the eval args here.
    let extra: list<string> = (if $relaxed { ["--relaxed"] } else { [] })
    let key: string = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.OPENAI_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    cd /Users/lattenero/Projects/agent-brain
    let outDir: string = $"/Users/lattenero/Projects/agent-brain/evals/artifacts/ab-($label)"
    ^mkdir -p $outDir
    mut runs: list<EvalRun> = []
    for run in 1..3 {
        print $"==> ($label) eval ($run)/3: started"
        let result: EvalRun = (run-eval $run $label $extra $outDir)
        $runs = ($runs | append $result)
        {updatedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), runs: $runs}
            | to json | save --force $"($WS)/ab-($label)-progress.json"
        print $"==> ($label) eval ($run)/3: target ($result.target)/($result.total) · answer ($result.answer5) · evidence ($result.evidence5) · p95 ($result.p95Ms)ms"
    }
    let targets: list<int> = ($runs | get target | sort)
    let answers: list<int> = ($runs | get answer5 | sort)
    let evidences: list<int> = ($runs | get evidence5 | sort)
    {
        completedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z")
        arm: $label
        flags: $extra
        runs: $runs
        summary: {
            medianTarget: ($targets | get 1)
            medianAnswer5: ($answers | get 1)
            medianEvidence5: ($evidences | get 1)
            maximumP95Ms: ($runs | get p95Ms | math max)
        }
    } | to json | save --force $"($WS)/ab-($label).json"
    print "COMPLETE"
}
