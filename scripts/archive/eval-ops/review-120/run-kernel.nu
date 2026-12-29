#!/usr/bin/env nu
# One deterministic kernel eval as a value: run, save its JSON, and report the
# retrieval counts the 120-case review needs. No chat or judge stage.
# aliases: strict

use /Users/lattenero/Scripts/lib/retry.nu [retry-probe]

type LabelText = string
type Id = string
type Count = int
type Millis = int
type Flag = bool
type FilePath = path
type DirPath = path
type ApiKey = string
type BinPath = path
type Ids = list<Id>
type Flags = list<string>
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
# boundary: the eval report is untrusted JSON; cases and metrics are read once.
type Report = any

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const READY_BUDGET_SECONDS: Count = 900

def count-top5 [cases: Report]: nothing -> Count {
    $cases | where {|case| ($case.rank? | default 999) <= 5} | length
}

def count-top1 [cases: Report]: nothing -> Count {
    $cases | where {|case| ($case.rank? | default 999) == 1} | length
}

def count-candidates [cases: Report]: nothing -> Count {
    $cases | where {|case| ($case.candidateRank? | default 999) <= 50} | length
}

def main [
    --suite: FilePath
    --label: LabelText
    --outdir: DirPath
    --relaxed
]: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) {
        error make {msg: "the local API key file is empty"}
    }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    let ready: Flag = (retry-probe $READY_BUDGET_SECONDS { ^$BIN embed "provider readiness probe" | ignore; true })
    if not $ready {
        error make {msg: "embedding provider did not answer within the readiness budget"}
    }
    let reportPath: FilePath = ($outdir | path join $"($label)-report.json")
    let stderrPath: FilePath = ($outdir | path join $"($label)-stderr.log")
    let extra: Flags = (if $relaxed { ["--relaxed"] } else { [] })
    let result: ShellRun = (^$BIN eval "--suite" $suite "--kernel" ...$extra "--out" $outdir | complete)
    $result.stdout | save --force $reportPath
    $result.stderr | save --force $stderrPath
    let report: Report = (try { $result.stdout | from json } catch { {} })
    let cases: Report = ($report | get -o cases | default [])
    let fresh: Report = (open "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/new-cases.json")
    let freshIds: Ids = ($fresh | get id)
    let carried: Report = ($cases | where {|case| $case.id not-in $freshIds})
    let added: Report = ($cases | where {|case| $case.id in $freshIds})
    let p50: Millis = ($report | get -o metrics.p50Ms | default 0)
    let p95: Millis = ($report | get -o metrics.p95Ms | default 0)
    print $"($label): exit ($result.exit_code) · total ($cases | length) · p50 ($p50) ms · p95 ($p95) ms"
    print $"  all      top5 (count-top5 $cases) · top1 (count-top1 $cases) · candidate@50 (count-candidates $cases)"
    print $"  carried  top5 (count-top5 $carried) · top1 (count-top1 $carried) · candidate@50 (count-candidates $carried)"
    print $"  added    top5 (count-top5 $added) · top1 (count-top1 $added) · candidate@50 (count-candidates $added)"
    print $"report: ($reportPath)"
    if not ($result.stderr | is-empty) { print $"stderr: ($stderrPath)" }
}
