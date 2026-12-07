# memory-embedding-cut.nu unit — the drill's honesty laws: a 503 with
# embed.ok=false is the only honest degraded report, the exposition equals the
# status answer it projects, stored memories never go backwards, and the
# breaker is owed an opening only if the extractor had work.
# kind: unit
use std/assert
source ../drills/memory-embedding-cut.nu

assert (degraded-honestly 503 false) "503 + embed.ok=false is the honest degraded report"
assert (not (degraded-honestly 200 true)) "a healthy 200 is not degraded"
assert (not (degraded-honestly 503 true)) "a 503 that still claims embed.ok is a contradiction"
assert (not (degraded-honestly 500 false)) "a 500 is a fault, not the dependency's degrade"

assert (projection-honest 3.0 3) "the exposition equals the status count"
assert (not (projection-honest 3.0 4)) "a drifting projection lies"
assert (not (projection-honest 0.0 1)) "a zeroed projection lies"

assert (memories-monotonic 10 10) "an unchanged store is fine"
assert (memories-monotonic 10 11) "growth is fine"
assert (not (memories-monotonic 10 9)) "a shrinking store means silent deletion"

assert (not (breaker-enforceable 0)) "no pending work: the breaker owes no opening"
assert (breaker-enforceable 1) "one pending turn is work the breaker must judge"
assert (breaker-enforceable 12) "a backlog is work"

print "memory-embedding-cut ok — honest 503, projection equality, monotonic store, breaker only under work"
exit 0
