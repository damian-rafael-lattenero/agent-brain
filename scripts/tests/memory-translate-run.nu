# memory-translate-run.nu unit — the two Telegram lines: success carries the
# report's four facts, failure carries stderr bounded to 201 characters so a
# multi-kilobyte failure still lands as one message.
# kind: unit
use std/assert
use ../memory-translate-run.nu [summary-line failure-line]

type TextLine = string
type SummaryLine = string
type Report = record<translated: int, batches: int, failedItems: int, backupTable: string>

let report: Report = {translated: 128, batches: 11, failedItems: 2, backupTable: "memories_backup_20261206"}
let line: SummaryLine = (summary-line $report)
assert equal $line "🌐 memory-translate: 128 memories translated in 11 batches (failed items: 2) — backup in memories_backup_20261206"

let prefix: TextLine = "🌐 <b>memory-translate FAILED</b> — "
let short: SummaryLine = (failure-line "connection refused")
assert equal $short $"($prefix)connection refused"

let long: TextLine = ((seq 1 300 | each {|_| "a" } | str join "") + "TAILMARK")
let bounded: SummaryLine = (failure-line $long)
assert ($bounded | str starts-with $prefix) "the failure line keeps its headline"
assert equal (($bounded | str length) - ($prefix | str length)) 201 "stderr is bounded to 201 characters"
assert (not ($bounded | str contains "TAILMARK")) "the tail beyond the bound is dropped"

print "memory-translate-run ok — success line exact, failure line bounded to 201 chars"
exit 0
