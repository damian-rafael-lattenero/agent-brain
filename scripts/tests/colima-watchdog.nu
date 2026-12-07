# colima-watchdog.nu unit — the launchd log line carries the TAIL of stderr:
# the last three lines, joined by " | ", so a 40-line compose failure still
# reads as one line and an empty capture says nothing rather than inventing
# a cause.
# kind: unit
use std/assert
use ../colima-watchdog.nu [failure-brief]

type ErrText = string
type BriefText = string

let long: ErrText = "level=info starting
level=info creating VM
level=error mount failed: stale file handle
level=error provision failed: exit 1
FATA[0003] error starting: exit status 1"
assert equal (failure-brief $long) "level=error mount failed: stale file handle | level=error provision failed: exit 1 | FATA[0003] error starting: exit status 1"

let short: ErrText = "first
second"
assert equal (failure-brief $short) "first | second"

let single: BriefText = (failure-brief "boom")
assert equal $single "boom"

assert equal (failure-brief "") "" "an empty capture renders nothing"

print "colima-watchdog ok — the brief is the last three stderr lines, one per line"
exit 0
