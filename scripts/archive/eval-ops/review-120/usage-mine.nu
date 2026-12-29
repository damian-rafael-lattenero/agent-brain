#!/usr/bin/env nu
# Mine the REAL query misses: grade a sample of the production usage log with
# the judge (usage-eval), then write the report where the miss analysis reads
# it. The retrieval columns come from real traffic, not from an eval suite.
# aliases: strict

use /Users/lattenero/Scripts/lib/log.nu [log-step]

type FilePath = path
type ApiKey = string
type BinPath = path
type Label = string
type Sample = int
type OutDir = path
type ExitCode = int
type ShellRun = record<exit_code: int, stdout: string, stderr: string>

const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const BIN: BinPath = "/tmp/brain-kap510-base/core/build/install/agent-brain/bin/agent-brain"
const OUTDIR: OutDir = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs"

def main [--label: Label = "usage-real", --sample: Sample = 60, --bin: BinPath = $BIN]: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) { error make {msg: "the local API key file is empty"} }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    let out: FilePath = ($OUTDIR | path join $"($label)-usage.json")
    log-step $"usage-eval: grading ($sample) real queries with ($bin)"
    let r: ShellRun = (^$bin usage-eval --sample $sample | complete)
    let code: ExitCode = $r.exit_code
    log-step $"usage-eval ended, exit ($code), writing ($out)"
    $r.stdout | save --force $out
    if $code != 0 and ($r.stdout | is-empty) {
        print -e ($r.stderr | str substring 0..800)
    }
    print $"exit ($code) -> ($out)"
}
