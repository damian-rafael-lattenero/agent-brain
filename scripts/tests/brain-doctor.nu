# brain-doctor unit — the failure headline is the LAST non-empty stderr line,
# and an empty capture says so instead of inventing one.
# kind: unit
use std/assert
use /Users/lattenero/Projects/agent-brain/scripts/brain-doctor.nu [why-line]

assert equal (why-line '') 'no stderr'
assert equal (why-line 'boom') 'boom'
assert equal (why-line "first\nsecond") 'second'

print 'brain-doctor ok — the failure headline folds to one line'
