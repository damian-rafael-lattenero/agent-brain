#!/usr/bin/env nu
# Wait for the embedding provider with a bounded readiness probe, then run the
# deterministic 120-case baseline exactly once.
# aliases: strict

use /Users/lattenero/Scripts/lib/retry.nu [retry-probe]

type FilePath = path
type Count = int
type ApiKey = string
type BinPath = path
type Flag = bool

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const RUNNER: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/run-kernel.nu"
const SUITE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/provisional-120.json"
const OUTDIR: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"
const BUDGET_SECONDS: Count = 1200

def main []: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) {
        error make {msg: "the local API key file is empty"}
    }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    let ready: Flag = (retry-probe $BUDGET_SECONDS { ^$BIN embed "provider readiness probe" | ignore; true })
    if not $ready {
        error make {msg: "embedding provider did not answer within the probe budget"}
    }
    print "embedding provider ready; launching the 120-case baseline"
    ^nu $RUNNER --suite $SUITE --label baseline --outdir $OUTDIR
}
