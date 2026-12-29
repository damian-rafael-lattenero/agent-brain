#!/usr/bin/env nu
# Run the two remaining frozen holdouts through the product reranker path.
# aliases: strict

type FilePath = path
type Text = string
type Label = string
type LabeledSuite = record<label: Label, suite: FilePath>
type LabeledSuites = list<LabeledSuite>

const RUNNER: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-chat-eval.nu"
const OUTDIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const JOBS: LabeledSuites = [
    {label: "blind-rerank-150-v2", suite: "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150-v2.json"}
    {label: "blind-rerank-150", suite: "/Users/lattenero/Projects/agent-brain/evals/suites/holdout-150.json"}
]

def main []: nothing -> nothing {
    for job in $JOBS {
        print $"=== ($job.label) ==="
        ^nu $RUNNER --suite $job.suite --label $job.label --outdir $OUTDIR
    }
}
