#!/usr/bin/env nu
# Run two more deterministic 120-case baselines, sequentially, each behind the
# provider readiness probe inside run-kernel.nu.
# aliases: strict

type FilePath = path
type Text = string
type Labels = list<Text>

const RUNNER: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-kernel.nu"
const SUITE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/provisional-120.json"
const OUTDIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const LABELS: Labels = ["repeat2" "repeat3"]

def main []: nothing -> nothing {
    for label in $LABELS {
        print $"starting ($label)"
        ^nu $RUNNER --suite $SUITE --label $label --outdir $OUTDIR
    }
}
