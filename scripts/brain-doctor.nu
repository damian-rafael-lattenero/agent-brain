#!/opt/homebrew/bin/nu
# brain-doctor.nu — the weekly corpus doctor pass, as a one-shot command the
# LaunchAgent calls. Runs the doctor CLI over the graded failures of the
# rag_query log (7d window) and announces ONE honest line on Telegram
# (send-only; the deploy lib's rule). The doctor CLI self-archives: it writes
# doctor-<stamp>.{md,json} + latest-doctor.{md,json} into evals/artifacts
# relative to ITS cwd — the plist sets WorkingDirectory to the repo, the same
# way the nightly's artifacts land there.
#
# Reactive by law: no sleeps anywhere — the CLI runs to completion and the
# exit code speaks (`complete` folds stderr's list-or-string shape first, the
# 15/11 drill trap). A failed doctor run is a LOUD failure (announce + exit 1),
# never a silent skip; the LaunchAgent one-shot means a failure is just next
# Sunday's retry. A run WITH failures is a finding, not a broken run: the
# exit stays 0 and the LOUD gate is the failure RATE (>= LOUD_RATE speaks
# bold), never the mere presence of failures.
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu [announce announce-loud]
use /Users/lattenero/Scripts/nushell-fp/mods/proc.nu fold-stderr
use /Users/lattenero/Scripts/lib/log.nu [log-step]

export type BinPath = string
export type KbNotesPath = string
export type LoudRate = float
export type Days = int
export type Limit = int
export type ApplyIndex = int
export type Count = int
export type Rate = float
export type Message = string
export type Slug = string
export type NotePath = string
export type TargetUri = string
export type ErrorText = string
export type WhyText = string
export type CausesText = string
export type Line = string
export type RepairText = string
export type ArgList = list<string>
export type Closure = closure
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>

# boundary: the doctor CLI's report is untrusted JSON; only gradedTotal, failedTotal, causes and cases are read.
export type DoctorAnswer = any

# boundary: one deferred proposal's JSON is untrusted; cause, query, targetUri and proposal are read.
export type CasePayload = any

export type CasePayloads = list<CasePayload>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KB_NOTES: KbNotesPath = "/Users/lattenero/Projects/nushell-kb/notes"

# The embed leg's key is env-only (Config.kt's opencodeKey); launchd carries no
# env, so read the durable file per call — serve-brain.nu's relay,
# health-check.nu's pattern. The judge/chat legs already fall back to this same
# file; the relay is the exact missing piece (20/12: the doctor failed LOUD on
# "embed: opencode API key is not set").
export type KeyPath = path
export type ApiKey = string

const KEY_FILE: KeyPath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

def cli [args: ArgList]: nothing -> ShellRun {
    let key: ApiKey = (if ($KEY_FILE | path exists) { open --raw $KEY_FILE | str trim } else { '' })
    with-env {OPENCODE_API_KEY: $key} { run-external $BIN ...$args | complete }
}

# Above this failure rate the line speaks LOUD: the corpus is failing a third
# of what the judge grades — worth the owner's eyes now, not Sunday scroll.
const LOUD_RATE: LoudRate = 0.4

# The failure headline: the last stderr line, or the honest "no stderr".
# pure
export def why-line [errText: ErrorText]: nothing -> WhyText {
    if ($errText | is-empty) { return "no stderr" }
    ($errText | lines | last)
}

# --apply N forces ONE deferred proposal (1-based, from the latest run).
def main [
    --days: Days = 7,
    --limit: Limit = 30,
    --apply: ApplyIndex
] : nothing -> nothing {
    if ($apply != null) {
        apply-proposal $apply --days $days
        return
    }
    let args: ArgList = (["doctor", "--days", ($days | into string), "--limit", ($limit | into string)])
    let run: ShellRun = (cli $args)
    if $run.exit_code != 0 {
        # fold-stderr (nushell-fp proc.nu): the fold born in THIS script goes
        # home — the complete record's stderr arrives string OR list-of-lines,
        # one source everywhere (the 15/11 drill trap).
        let errText: ErrorText = (fold-stderr $run)
        let why: WhyText = (why-line $errText)
        announce-loud $"🩺 <b>Corpus doctor FAILED</b> — ($why | str substring 0..160)"
        print $"corpus doctor failed: ($why)"
        exit 1
    }
    let report: DoctorAnswer = ($run.stdout | from json)
    let graded: Count = ($report.gradedTotal? | default 0)
    let failed: Count = ($report.failedTotal? | default 0)
    if $graded == 0 {
        let line: Line = "🩺 Corpus doctor: the judge graded nothing in the window — nothing to diagnose (the honest zero)."
        announce $line
        print $line
        return
    }
    let rate: Rate = ($failed / $graded)
    let causes: CausesText = (
        $report.causes?
        | default {}
        | items {|wire, n| $"($wire): ($n)" }
        | str join " · "
    )
    let line: Line = (
        $"🩺 Corpus doctor: ($failed) failures / ($graded) graded ((($rate * 100 | math round) | into string)%) — ($causes)"
    )
    if $rate >= $LOUD_RATE {
        announce-loud $"🩺 <b>Corpus doctor HIGH</b> — ($line)"
    } else {
        announce $line
    }
    print $line
}

# --apply N: force ONE deferred proposal (the doctor's thunk). The repair is
# dispatch by cause (the mode-table law):
#   CORPUS_GAP  → scaffold the note the proposal describes (the proposal
#                 text rides IN the note as the TODO — never auto-written
#                 content, the owner fills it) + reindex the file
#   STALE_DOC   → reindex the served target (the doc exists, refresh it)
#   anything else → honest no-op (the proposal is prose for the owner)
# The thunk is built from the case data at force time — the proposal JSON IS
# the persisted thunk, the closure rebuilds itself from it.
def repair-case [case: CasePayload]: nothing -> RepairText {
    let slug: Slug = ($case.query | str lowercase | str replace -a ' ' '-' | str substring 0..59)
    let repair: Closure = (match $case.cause {
        "CORPUS_GAP" => {||
            let notePath: NotePath = $"($KB_NOTES)/corpus-gap-($slug).md"
            log-step $"brain-doctor: ensuring corpus-gap note ($notePath | path basename)"
            if not ($notePath | path exists) {
                $"# TODO corpus gap — write me\n\nQuery that missed: ($case.query)\nJudge cause: ($case.cause)\n\nProposal:\n\n($case.proposal)\n" | save -f $notePath
            }
            let {exit_code: $code}: ShellRun = (cli ["index" $notePath])
            $"scaffolded + indexed ($notePath | path basename) — index exit ($code)"
        }
        "STALE_DOC" => {||
            let target: TargetUri = ($case.targetUri? | default "")
            if ($target | is-empty) { return "no targetUri — nothing to refresh" }
            let {exit_code: $code}: ShellRun = (cli ["index" $target])
            $"reindexed ($target | path basename) — index exit ($code)"
        }
        _ => {|| $"cause ($case.cause) is prose for the owner — no mechanical repair" }
    })
    # force (thunk f) with an immediate force = do f — the thunk earns its
    # keep only when the deferred decision is STORED (the proposal JSON) and
    # the closure rebuilds at force time. Here: direct call (the owner's
    # identity catch, 21/11).
    do $repair
}

def apply-proposal [n: ApplyIndex, --days: Days = 7]: nothing -> nothing {
    let {exit_code: $code, stdout: $stdout}: ShellRun = (cli ["doctor" "--days" ($days | into string) "--limit" "30"])
    if $code != 0 {
        print "apply: the doctor run failed — nothing to apply"
        exit 1
    }
    let report: DoctorAnswer = ($stdout | from json)
    let cases: CasePayloads = ($report.cases? | default [])
    let pick: CasePayloads = ($cases | enumerate | where {|it| ($it.index + 1) == $n } | get item)
    if ($pick | is-empty) {
        print $"apply: no proposal numbered ($n) — the doctor graded ($cases | length) cases"
        exit 1
    }
    let case: CasePayload = ($pick | get 0)
    let result: RepairText = (repair-case $case)
    let line: Line = $"🩺 proposal ($n) applied — ($case.cause): ($result)"
    announce $line
    print $line
}
