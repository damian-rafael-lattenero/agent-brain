#!/usr/bin/env nu
# One full eval through the product retrieval graph with a NAMED second stage
# (cross today). Same contract as run-chat-eval.nu, plus AB_RAG_RERANK_STAGE.
# aliases: strict

use /Users/lattenero/Scripts/lib/retry.nu [retry-probe]
use /Users/lattenero/Scripts/lib/log.nu [log-step]

type LabelText = string
type Count = int
type ExitCode = int
type Text = string
type FilePath = path
type DirPath = path
type ApiKey = string
type BinPath = path
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
type Flag = bool
type Flags = list<string>
type Depth = int
# boundary: the eval report is untrusted JSON; only cases[].rank is read.
type Report = any

# A PINNED copy, not the shared install dir: a concurrent `installDist` in the
# repo replaces jars under a running JVM and the eval dies on a lazy class load
# (measured 2026-12-08 18:06: ClassNotFoundException ModelIdentity).
const BIN: BinPath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/pinned-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const READY_BUDGET_SECONDS: Count = 900

def count-top5 [cases: Report]: nothing -> Count {
    $cases | where {|case| ($case.rank? | default 999) <= 5} | length
}

def count-top1 [cases: Report]: nothing -> Count {
    $cases | where {|case| ($case.rank? | default 999) == 1} | length
}

def main [
    --suite: FilePath
    --label: LabelText
    --outdir: DirPath
    --stage: Text = "cross"
    --bin: BinPath = $BIN
    --relaxed
    --depth: Depth = 0
]: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) { error make {msg: "the local API key file is empty"} }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    $env.AB_RAG_RERANK_STAGE = $stage
    if $depth > 0 { $env.AB_RAG_RETRIEVAL_DEPTH = ($depth | into string) }
    let ready: Flag = (retry-probe $READY_BUDGET_SECONDS {
        let probe: ShellRun = (^$bin embed "provider readiness probe" | complete)
        $probe.exit_code == 0
    })
    if not $ready { error make {msg: "embedding provider did not answer within the readiness budget"} }
    let extra: Flags = (if $relaxed { ["--relaxed"] } else { [] })
    let reportPath: FilePath = ($outdir | path join $"($label)-report.json")
    # stderr stays attached to the tab: the eval logs one line per graded case,
    # so the run announces itself and silence is the alarm. No capture, no
    # heartbeat timer — the pulse is the work itself.
    log-step $"($label): eval starts, stage ($stage), suite ($suite | path basename)"
    $env.LAST_EXIT_CODE = 0
    try { ^$bin eval "--suite" $suite "--rerank" ...$extra "--out" $outdir | save --raw --force $reportPath } catch { }
    let code: ExitCode = ($env.LAST_EXIT_CODE? | default (-1))
    log-step $"($label): eval ended, exit ($code)"
    let report: Report = (try { open --raw $reportPath | from json } catch { {} })
    let cases: Report = ($report | get -o cases | default [])
    let p50: Count = ($report | get -o metrics.p50Ms | default 0)
    let p95: Count = ($report | get -o metrics.p95Ms | default 0)
    print $"($label): exit ($code) · stage ($stage) · total ($cases | length) · top5 (count-top5 $cases) · top1 (count-top1 $cases) · p50 ($p50) ms · p95 ($p95) ms"
    print $"report: ($reportPath)"
    # the completion EVENT the watcher binds to: written once, after the summary
    let donePath: FilePath = ($outdir | path join $"($label).done")
    log-step $"($label): done marker at ($donePath)"
    $code | into string | save --force $donePath
}
