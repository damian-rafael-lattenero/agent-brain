#!/usr/bin/env nu
# Two more full 240-case production runs, sequentially, behind provider retry.
# aliases: strict

type FilePath = path
type Text = string
type Labels = list<Text>

const RETRY: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-kernel-retry.nu"
const SUITE: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const OUTDIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const LABELS: Labels = ["final240-2" "final240-3"]

def main []: nothing -> nothing {
    for label in $LABELS {
        ^nu $RETRY --suite $SUITE --label $label --outdir $OUTDIR
    }
}
