#!/usr/bin/env nu
# Run the three frozen holdout suites ONCE through the product path with the
# chosen second stage. Nothing writes the suites; their hashes are the receipt.
# aliases: strict

type FilePath = path
type Label = string
type Text = string
type OutDir = path
type Job = record<label: Label, suite: FilePath>
type Jobs = list<Job>

const RUNNER: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-stage-eval.nu"
const OUTDIR: OutDir = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const SUITES: Jobs = [
    {label: "240", suite: "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-240.json"}
    {label: "150-v2", suite: "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150-v2.json"}
    {label: "150", suite: "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150.json"}
]

def main [--stage: Text = "cross"]: nothing -> nothing {
    for job in $SUITES {
        let label: Label = $"blind-($stage)-($job.label)"
        print $"=== ($label) ==="
        ^nu $RUNNER --suite $job.suite --label $label --outdir $OUTDIR --stage $stage
    }
}
