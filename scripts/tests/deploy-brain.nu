# deploy-brain.nu unit — the wait's arithmetic: the job's probe budget
# (tries x spacing) is 45 s and MUST fit inside the 90 s recv deadline the main
# thread waits on, or a live job is killed and the deploy reports a false
# failure while the brain was merely cold.
# kind: unit
use std/assert
use ../deploy-brain.nu [probe-budget READY_TRIES PROBE_SPACING READY_DEADLINE]

type ProbeTries = int
type ProbeSpacing = duration
type Deadline = duration

assert equal $READY_TRIES 90
assert equal $PROBE_SPACING 500ms
assert equal $READY_DEADLINE 90sec

let budget: Deadline = (probe-budget 90 500ms)
assert equal $budget 45sec "90 tries spaced 500 ms is 45 s of probing"
assert ((probe-budget $READY_TRIES $PROBE_SPACING) < $READY_DEADLINE) "the job's worst case fits inside the recv deadline"
assert equal (probe-budget 1 500ms) 500ms
assert equal (probe-budget 0 500ms) 0sec

# The margin is what makes a cold JVM survivable: half the deadline stays free.
assert greater ($READY_DEADLINE - (probe-budget $READY_TRIES $PROBE_SPACING)) 30sec "a cold JVM keeps a real margin"

print "deploy-brain ok — 45 s probe budget inside the 90 s deadline"
exit 0
