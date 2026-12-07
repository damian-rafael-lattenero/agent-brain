# lib.nu unit — the drills' shared helpers: a metric reads by its exact series
# (last line wins, a longer sibling name never matches), absence is an error for
# a required metric but a fact for presence, and the selector is exactly-one.
# kind: unit
use std/assert
use ../drills/lib.nu [metric-value metric-present require selector-check]

type Exposition = string
type MetricValue = float
type SelectorOk = bool
type SelectorMessage = string

let body: Exposition = "brain_memory_memories_total 9
brain_memory_memories 3
brain_bus_lag_bytes{transport=\"file\"} 0
brain_memory_memories 4"

# The exact series wins over its longer sibling, and the LAST occurrence wins.
let memories: MetricValue = (metric-value $body "brain_memory_memories")
assert equal $memories 4.0 "the exact series must read its last line, not brain_memory_memories_total"

let labelled: MetricValue = (metric-value $body 'brain_bus_lag_bytes{transport="file"}')
assert equal $labelled 0.0 "a labelled series is matched by its full rendered name"

assert (try { metric-value $body "brain_never_existed" | ignore; false } catch { true }) "a required metric that is absent must raise, never invent a value"
assert (metric-present $body "brain_memory_memories") "a series in the exposition is present"
assert (not (metric-present $body "brain_never_existed")) "a series outside the exposition is absent"

assert (try { require true "never raised"; true } catch { false }) "a true condition passes silently"
assert (try { require false "lag is nonzero" | ignore; false } catch { true }) "a false condition stops the run"

# The exactly-one selector: both, neither, and each single target.
let both: SelectorOk = (selector-check "com.zcode.agent-brain" 4242).ok
assert (not $both) "label AND pid is ambiguous"
let neither: SelectorOk = (selector-check "" 0).ok
assert (not $neither) "no target at all is ambiguous"
let byLabel: SelectorOk = (selector-check "com.zcode.agent-brain" 0).ok
assert $byLabel "a label alone is a target"
let byPid: SelectorOk = (selector-check "" 4242).ok
assert $byPid "a pid alone is a target"
let refusal: SelectorMessage = (selector-check "" 0).message
assert equal $refusal "give exactly one of --label (launchd job) or --pid (bare process)"

print "drills lib ok — exact series, last line, presence, require, exactly-one selector"
exit 0
