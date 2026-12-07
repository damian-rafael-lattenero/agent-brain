# bus-cut.nu unit — the drill's two laws: a restart may re-ingest at most ONE
# event (more means the tailer ignored its persisted offset), and a fresh
# process's loop is alive only while its heartbeat is younger than 60 s.
# The drill's own main is sourced but never run (exit 0 below).
# kind: unit
use std/assert
source ../drills/bus-cut.nu

# The persisted-offset law: the delta is arithmetic, the budget is 1.
assert equal (reingest-delta 3 4) 1
assert equal (reingest-delta 100 100) 0
assert (within-reingest-budget 3 4) "one re-read event is the tolerated mid-batch line"
assert (within-reingest-budget 3 3) "no re-ingestion at all is the clean restart"
assert (not (within-reingest-budget 3 5)) "two re-ingested events mean the offset was not resumed"
assert (not (within-reingest-budget 0 250)) "a full replay is not a resume"

# Liveness: sub-minute heartbeat is alive; the 15/11 degradation (25-60 s) is not.
assert (heartbeat-alive 0.4) "a fresh loop beats sub-second"
assert (heartbeat-alive 59.9) "just inside the budget is alive"
assert (not (heartbeat-alive 60.0)) "exactly the budget is not alive"
assert (not (heartbeat-alive 300.0)) "a five-minute-old heartbeat is a dead loop"

# The selector the drill refuses to run without.
assert (not (selector-check "" 0).ok) "no cut target must refuse"

print "bus-cut ok — re-ingest budget 1, heartbeat under 60 s, selector refuses an empty target"
exit 0
