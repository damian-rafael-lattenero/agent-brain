# The launchd entry point reads the durable embedding key once; a missing file
# produces no key, so main preserves an explicitly configured environment.
# kind: unit
# kind: e2e
use std/assert
use /Users/lattenero/Projects/agent-brain/scripts/rag-nightly.nu [read-embedding-key score-line embed-read-line night-ok leg night-verdict night-line ok-mark memory-detail]

type Score = record<passed: int, total: int, gate: float, ok: bool, misses: list<string>>
type Line = string
type LegRow = record<name: string, ok: bool, detail: string>
type LegRows = list<LegRow>
type VerdictRow = record<ok: bool, passed: int, total: int, failing: list<string>>

let embed: Score = {passed: 7, total: 8, gate: 0.8, ok: true, misses: []}
let rerank: Score = {passed: 8, total: 8, gate: 0.8, ok: true, misses: []}
assert (night-ok $embed $rerank) "both axes above their gate is a green night"
assert (not (night-ok $embed ($rerank | update passed 5 | update ok false))) "a rerank miss is a red night"
let line: Line = (score-line $embed $rerank)
assert equal $line "embed 7/8 · rerank 8/8" "the Telegram line names both axes"
assert equal (embed-read-line {calls: 4, failures: 1, timeouts: 1, p50Ms: 1200, p95Ms: 9000}) "embed-read p50 1200ms p95 9000ms calls 4 timeouts 1"
assert equal (embed-read-line null) "embed-read n/a"
assert equal (embed-read-line {calls: 0, failures: 0, timeouts: 0}) "embed-read calls 0 timeouts 0"

let green: LegRows = [(leg "substrate" true "ready") (leg "learning" true "backlog 0")]
let greenVerdict: VerdictRow = (night-verdict $green)
assert $greenVerdict.ok "every leg green is a green night"
assert equal $greenVerdict.passed 2
assert equal $greenVerdict.total 2
assert equal $greenVerdict.failing []
assert equal (night-line $greenVerdict) "🌙 brain nightly: 2/2 layers ✅"
let mixed: LegRows = [(leg "substrate" true "ready") (leg "learning" false "worker beat -1 ms")]
let redVerdict: VerdictRow = (night-verdict $mixed)
assert (not $redVerdict.ok) "one red leg reddens the night"
assert equal $redVerdict.passed 1
assert equal $redVerdict.failing ["learning"]
assert equal (night-line $redVerdict) "🌙 brain nightly: 1/2 layers — red: learning"
assert (not (night-verdict []).ok) "an empty night is not green"
assert equal (ok-mark true) "✓"
assert equal (ok-mark false) "✗"

assert equal (memory-detail {hits: 2, error: ""} 842) "2 memories in 842 ms"
assert equal (memory-detail {hits: 0, error: ""} 913) "0 memories in 913 ms"
assert equal (memory-detail {hits: -1, error: "HTTP 503\nprovider timed out"} 15000) "/memory/search failed in 15000 ms: HTTP 503 provider timed out"
let longError: Line = (0..299 | each { "x" } | str join "")
let failurePrefix: Line = "/memory/search failed in 15000 ms: "
let cappedFailure: Line = (memory-detail {hits: -1, error: $longError} 15000)
assert equal ($cappedFailure | str length) (($failurePrefix | str length) + 240) "provider failures stay bounded"

assert equal (read-embedding-key "/Users/lattenero/Projects/agent-brain/scripts/tests/fake-api-key.txt") "test-opencode-key"
assert equal (read-embedding-key "/Users/lattenero/Projects/agent-brain/scripts/tests/absent-api-key.txt") ""

print "rag-nightly ok — key relay, two-axis scores, night verdict fold, memory probe detail"
