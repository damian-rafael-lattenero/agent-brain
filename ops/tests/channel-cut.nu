# channel-cut.nu unit — the drill's projection laws: the gauge is the persisted
# machine's truth (down -> 1, up -> 0), a restart is visible only as a counter
# BELOW its pre-cut value, and a missing gauge reads the sentinel, not a number.
# kind: unit
use std/assert
source ../drills/channel-cut.nu

type Exposition = string

assert equal (expected-gauge true) 1.0
assert equal (expected-gauge false) 0.0

assert (counter-reset 7.0 2.0) "a new process starts below the pre-cut counter"
assert (not (counter-reset 2.0 2.0)) "an equal counter is not a reset"
assert (not (counter-reset 2.0 7.0)) "a growing counter is a continuation, not a reset"

let body: Exposition = "bot_poller_cycles_total 12
bot_zconn_down 1
bot_brain_failures_total 0"

assert equal (optional-metric $body "bot_zconn_down" (-1.0)) 1.0 "a present gauge reads its value"
assert equal (optional-metric $body "bot_zconn_absent" (-1.0)) (-1.0) "an absent gauge reads the sentinel"

assert (not (selector-check "" 0).ok) "no cut target must refuse"

print "channel-cut ok — persisted gauge projection, visible reset, absent gauge sentinel"
exit 0
