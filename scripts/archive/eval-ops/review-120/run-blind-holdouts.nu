#!/usr/bin/env nu
# Run the three frozen holdouts in sequence, each behind the bounded provider
# retry. These suite files are never edited by this audit.
# aliases: strict

type FilePath = path
type Text = string
type Label = string
type LabeledSuite = record<label: Label, suite: FilePath>
type LabeledSuites = list<LabeledSuite>

const RETRY: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-kernel-retry.nu"
const SUITES: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites"
const OUTDIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const JOBS: LabeledSuites = [
    {label: "blind-holdout-240", suite: "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-240.json"}
    {label: "blind-holdout-150-v2", suite: "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150-v2.json"}
    {label: "blind-holdout-150", suite: "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150.json"}
]

def main []: nothing -> nothing {
    for job in $JOBS {
        print $"=== ($job.label) ==="
        ^nu $RETRY --suite $job.suite --label $job.label --outdir $OUTDIR
    }
}
