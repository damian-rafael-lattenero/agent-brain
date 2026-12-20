#!/opt/homebrew/bin/nu
# brain-dream.nu — the weekly dream pass, as a one-shot command the LaunchAgent
# calls. Runs the dream CLI over the COOLING clusters, keeps the DreamReport as
# a dated artifact (the measurement of what the system consolidated) and
# announces one honest line on Telegram (send-only; the deploy lib's same rule).
#
# Reactive by law: no sleeps anywhere — the CLI runs to completion and the
# exit code speaks. A failed dream is a LOUD failure (announce + exit 1), never
# a silent skip, but it must never take the agent down: the LaunchAgent runs
# this one-shot with StartCalendarInterval, so a failure is just next Sunday's
# retry.
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu [announce]
use /Users/lattenero/Scripts/nushell-fp/mods/proc.nu fold-stderr

export type BinPath = string
export type ArtifactsPath = string
export type Limit = int
export type ArgList = list<string>
export type Stamp = string
export type ArtifactPath = string
export type ModeText = string
export type ErrorText = string
export type WhyText = string
export type LineText = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>

# boundary: the dream CLI's report is untrusted JSON; scanned/clusters/judged/invalidated/merged/distinct are read.
export type DreamReport = any

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const ARTIFACTS: ArtifactsPath = "/Users/lattenero/Projects/agent-brain/evals/artifacts"

# The embed leg's key is env-only (Config.kt's opencodeKey); launchd carries no
# env, so read the durable file per call — serve-brain.nu's relay,
# health-check.nu's pattern. The judge/chat legs already fall back to this same
# file; the relay is the exact missing piece (20/12: dream failed LOUD on
# "embed: opencode API key is not set").
export type KeyPath = path
export type ApiKey = string

const KEY_FILE: KeyPath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

def cli [args: ArgList]: nothing -> ShellRun {
    let key: ApiKey = (if ($KEY_FILE | path exists) { open --raw $KEY_FILE | str trim } else { '' })
    with-env {OPENCODE_API_KEY: $key} { run-external $BIN ...$args | complete }
}

# pure
export def why-line [errText: ErrorText]: nothing -> WhyText {
    if ($errText | is-empty) { return "no stderr" }
    ($errText | lines | last)
}

# The one honest line: what the pass scanned, judged and merged, and where the
# report lives. Pure: the artifact is reduced to its basename, nothing is read.
export def dream-line [report: DreamReport, mode: ModeText, artifact: ArtifactPath]: nothing -> LineText {
    (
        $"😴 dream ($mode): scanned ($report.scanned) · clusters ($report.clusters) · " +
        $"judged ($report.judged) · invalidated ($report.invalidated) · merged ($report.merged) · " +
        $"distinct ($report.distinct) · artifact ($artifact | path basename)"
    )
}

# Max COOLING memories examined per pass.
def main [
    --limit: Limit = 200,
    --dry-run
] : nothing -> nothing {
    let args: ArgList = (["dream", "--limit", ($limit | into string)] ++ (if $dry_run { ["--dry-run"] } else { [] }))
    let stamp: Stamp = (date now | format date "%Y%m%d-%H%M%S")
    let artifact: ArtifactPath = ($"($ARTIFACTS)/dream-($stamp).json")
    let mode: ModeText = (if $dry_run { "dry-run" } else { "apply" })

    let run: ShellRun = (cli $args)
    if $run.exit_code != 0 {
        # fold-stderr (nushell-fp proc.nu): the complete record's stderr
        # arrives string OR list-of-lines — one fold, everywhere (the 15/11
        # drill trap's single source, adopted here).
        let errText: ErrorText = (fold-stderr $run)
        let why: WhyText = (why-line $errText)
        announce $"😴 dream FAILED — ($why | str substring 0..160)"
        print $"dream failed: ($why)"
        exit 1
    }
    # The report is the artifact AND the summary: judged/invalidated/merged per cluster.
    $run.stdout | save -f $artifact
    let report: DreamReport = ($run.stdout | from json)
    let line: LineText = (dream-line $report $mode $artifact)
    announce $line
    print $line
    # The full report rides the artifact; the console gets the one line and the
    # machine-readable tail (nushell has no printJson — that is the CLI's name).
    print ($report | to json -r)
}
