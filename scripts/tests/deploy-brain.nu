# deploy-brain.nu unit — the wait's pure core: the script's deadline is a
# duration and retry-probe spends whole seconds, so the conversion must stay
# exact and the budget must stay the 90 s the phase announce promises.
# kind: unit
use std/assert
use ../deploy-brain.nu [budget-seconds READY_DEADLINE]

type BudgetSeconds = int

assert equal $READY_DEADLINE 90sec

let seconds: BudgetSeconds = (budget-seconds 90sec)
assert equal $seconds 90 "the 90 s deadline converts to a 90 s budget"
assert equal (budget-seconds 1sec) 1
assert equal (budget-seconds 2500ms) 2 "a sub-second tail truncates, never rounds up"

print "deploy-brain ok — the 90 s deadline converts to a whole-second budget"
exit 0
