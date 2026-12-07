#!/Users/lattenero/.local/bin/nu-nightly
# memory-translate-run.nu — ONE-SHOT wrapper for the English-corpus
# migration: runs translate-legacy over ALL untranslated memories (backup
# first, judge batch per 12, re-embedded in place, translated_at marker) and
# speaks ONE Telegram line with the verdict (loud on failure — the house
# law). The translation costs deepseek tokens by the owner's explicit OK.
#
# The database's readiness is its docker HEALTH event, never a poll: the
# compose service carries pg_isready, and `await-healthy` subscribes to
# `health_status` (replaying with --since). A database that never reports
# healthy is a real failure and is said loud.

use /Users/lattenero/Scripts/lib/deploy.nu [announce announce-loud]
use /Users/lattenero/Scripts/lib/docker-event.nu await-healthy

export type BinPath = string
export type ContainerName = string
export type TextLine = string
export type SummaryLine = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type TranslateReport = record<translated: int, batches: int, failedItems: int, backupTable: string>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const PG_CONTAINER: ContainerName = "agent-brain-pg"

# The one Telegram line on success: counts, batches, failures, backup table.
# The failure count is CONCATENATED, not interpolated: `(failed items: …)`
# inside an interpolated string parses as an external call to `failed` and
# killed the announce at runtime (found by the unit test, 6/12).
export def summary-line [report: TranslateReport]: nothing -> SummaryLine {
    let head: TextLine = $"🌐 memory-translate: ($report.translated) memories translated in ($report.batches) batches"
    let failures: TextLine = "(failed items: " + ($report.failedItems | into string) + ")"
    let backup: TextLine = $" — backup in ($report.backupTable)"
    $head + " " + $failures + $backup
}

# The one Telegram line on failure: bounded so a long stderr still fits the message.
export def failure-line [stderrText: TextLine]: nothing -> SummaryLine {
    $"🌐 <b>memory-translate FAILED</b> — ($stderrText | str substring 0..200)"
}

def main []: nothing -> nothing {
    print $"== memory-translate (date now | format date '%Y-%m-%d %H:%M') =="

    # At login the database may still be starting (measured 26/11: the boot
    # run died on "Connection is not available"). The healthcheck is the event.
    if not (await-healthy $PG_CONTAINER 3min) {
        announce-loud "🌐 <b>memory-translate SKIPPED</b> — the database never reported healthy within 3 minutes"
        exit 1
    }

    let run: ShellRun = (do { ^$BIN translate-legacy } | complete)
    print $"translate-legacy: exit ($run.exit_code)"
    if $run.exit_code != 0 {
        print ($run.stderr | str substring 0..400)
        announce-loud (failure-line $run.stderr)
        exit 1
    }
    let report: TranslateReport = ($run.stdout | from json)
    announce (summary-line $report)
}
