# stack-up.nu unit — the boot chain's data: exactly the five one-shot agents
# launchd must fire once Postgres answers, in order. A typo in this list kicks
# nothing and says only "exit 5" in the log, so the list is pinned here.
# kind: unit
use std/assert
use ../stack-up.nu [ONE_SHOTS]

type LabelText = string
type Labels = list<LabelText>

let expected: Labels = [
    "com.zcode.agent-brain-index"
    "com.zcode.bot-recorder"
    "com.zcode.bot-comparator"
    "com.zcode.bot-healer"
    "com.zcode.memory-translate"
]
assert equal $ONE_SHOTS $expected "the boot chain fires exactly these five one-shots, in this order"
assert equal ($ONE_SHOTS | length) 5
assert equal ($ONE_SHOTS | uniq | length) 5 "no label is fired twice"
assert (($ONE_SHOTS | where {|l| not ($l | str starts-with "com.zcode.") } | is-empty)) "every label is a launchd job"

print "stack-up ok — the five boot one-shots, unique, in order"
exit 0
