#!/usr/bin/env nu
# Export the product retrieval's per-case candidate list (default depth 50)
# as one QueryResponse JSON per suite case. The offline reranker A/B reads
# these files; the live brain config applies, so the candidate set is the one
# production would score. Resume-safe: an existing case file is skipped.
# aliases: strict

use /Users/lattenero/Scripts/lib/retry.nu [retry-probe]

type Id = string
type Count = int
type Flag = bool
type Text = string
type FilePath = path
type DirPath = path
type ApiKey = string
type BinPath = path
type TryBudget = int
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
# boundary: the suite file is untrusted JSON; only id and question are read.
type Case = record<id: string, question: string>
type Cases = list<Case>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const TRY_BUDGET_SECONDS: TryBudget = 180

def query-with-retry [question: Text, out: FilePath]: nothing -> Flag {
    retry-probe $TRY_BUDGET_SECONDS {
        let result: ShellRun = (^$BIN query $question --k 50 | complete)
        if $result.exit_code == 0 and not ($result.stdout | is-empty) {
            $result.stdout | save --force $out
            true
        } else {
            false
        }
    }
}

def export-one [case: Case, outdir: DirPath]: nothing -> nothing {
    let out: FilePath = ($outdir | path join $"($case.id).json")
    if ($out | path exists) { return }
    let ok: Flag = (query-with-retry $case.question $out)
    if not $ok { error make {msg: $"candidate export stopped at ($case.id) after the retry budget"} }
}

def main [--suite: FilePath, --outdir: DirPath]: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    if ($key | is-empty) { error make {msg: "the local API key file is empty"} }
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    if not ($outdir | path exists) { mkdir $outdir }
    let cases: Cases = (open --raw $suite | from json | get cases | select id question)
    let total: Count = ($cases | length)
    mut done: Count = 0
    for case in $cases {
        export-one $case $outdir
        $done = $done + 1
        if (($done mod 10) == 0) or ($done == $total) { print $"($done)/($total)" }
    }
    print $"exported ($done)/($total) to ($outdir)"
}
