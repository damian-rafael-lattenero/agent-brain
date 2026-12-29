#!/usr/bin/env nu
# One full eval through the product retrieval graph with the existing bounded
# reranker enabled. This is the chat path, unlike run-kernel.nu.
# aliases: strict

use /Users/lattenero/Scripts/lib/retry.nu [retry-probe]

type LabelText = string
type Count = int
type FilePath = path
type DirPath = path
type ApiKey = string
type BinPath = path
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
type Flag = bool
type Flags = list<string>
type Depth = int
# boundary: the eval report is untrusted JSON; only cases[].rank is read.
type Untrusted = any

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const READY_BUDGET_SECONDS: Count = 900

def count-top5 [cases: Untrusted]: nothing -> Count {
    $cases | where {|case| ($case.rank? | default 999) <= 5} | length
}

def count-top1 [cases: Untrusted]: nothing -> Count {
    $cases | where {|case| ($case.rank? | default 999) == 1} | length
}

def main [--suite: FilePath, --label: LabelText, --outdir: DirPath, --relaxed, --depth: Depth = 0]: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) { error make {msg: "the local API key file is empty"} }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    if $depth > 0 { $env.AB_RAG_RETRIEVAL_DEPTH = ($depth | into string) }
    let ready: Flag = (retry-probe $READY_BUDGET_SECONDS { ^$BIN embed "provider readiness probe" | ignore; true })
    if not $ready { error make {msg: "embedding provider did not answer within the readiness budget"} }
    let extra: Flags = (if $relaxed { ["--relaxed"] } else { [] })
    let result: ShellRun = (^$BIN eval "--suite" $suite "--rerank" ...$extra "--out" $outdir | complete)
    let reportPath: FilePath = ($outdir | path join $"($label)-report.json")
    let stderrPath: FilePath = ($outdir | path join $"($label)-stderr.log")
    $result.stdout | save --force $reportPath
    $result.stderr | save --force $stderrPath
    let report: Untrusted = (try { $result.stdout | from json } catch { {} })
    let cases: Untrusted = ($report | get -o cases | default [])
    print $"($label): exit ($result.exit_code) · total ($cases | length) · top5 (count-top5 $cases) · top1 (count-top1 $cases)"
    print $"report: ($reportPath)"
}
