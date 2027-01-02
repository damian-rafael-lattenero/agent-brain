# The launchd entry point reads the durable embedding key once; a missing file
# produces no key, so main preserves an explicitly configured environment.
# kind: unit
# kind: e2e
use std/assert
use /Users/lattenero/Projects/agent-brain/scripts/rag-nightly.nu [read-embedding-key score-line embed-read-line night-ok leg night-verdict night-line ok-mark memory-detail transport-reason parse-ready-body ready-summary classify-ready run-ready-probes judge-failure-detail numbers-detail]

type Score = record<passed: int, total: int, gate: float, ok: bool, misses: list<string>>
type Line = string
type LegRow = record<name: string, ok: bool, detail: string>
type LegRows = list<LegRow>
type VerdictRow = record<ok: bool, passed: int, total: int, failing: list<string>>
type Probe = record<kind: string, http_status: int, status: string, db_ok: bool, embed_ok: bool, reason: string, ms: int>
type Decision = record<done: bool, ok: bool, detail: string>
type ProbeThunks = list<closure>
type GapFn = closure
# boundary: literal HTTP bodies fed into the boundary parser under test
type HttpBody = any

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

# --- substrate /ready readiness: honest causes + bounded retry ---

# nu's timeout msg is bare "I/O error": the reason must name the timeout/refusal, never "over 8 s".
assert equal (transport-reason "I/O error" "Io(IoError { kind: Std(TimedOut, Sealed), span: Span[1..2] })" 30012) "timed out after 30012 ms"
assert equal (transport-reason "I/O error" "Io(IoError { kind: Std(ConnectionRefused) })" 4) "connection refused after 4 ms"
assert ((transport-reason "I/O error" "Io(other)" 9) | str contains "I/O error")

# The 2026-12-27 failure shape: a remote embed probe answering ok AFTER 8 s (11,200 ms) is READY.
let slow_ok_body: HttpBody = {status: "ok", version: "test", checks: {db: {ok: true}, embed: {ok: true, detail: "embedded 1 probe(s)"}}}
let slow_ok: Probe = (parse-ready-body 200 $slow_ok_body 11200)
assert ($slow_ok.db_ok and $slow_ok.embed_ok)
let slow_decision: Decision = (classify-ready $slow_ok 1 3)
assert ($slow_decision.done and $slow_decision.ok)
assert equal $slow_decision.detail "ready ok db true embed true in 11200 ms"

# Tonight's exact sequence: transport timeout at 8,005 ms on attempt 1, ready on attempt 2;
# the third (poison) thunk must NEVER run once attempt 2 is ready.
let timeout_probe: Probe = {kind: "transport", http_status: -1, status: "", db_ok: false, embed_ok: false, reason: (transport-reason "I/O error" "Std(TimedOut)" 8005), ms: 8005}
assert (not (classify-ready $timeout_probe 1 3).done) "a timeout on attempt 1 retries instead of reddening immediately"
let no_wait: GapFn = {|attempt| $attempt | ignore }
let recovered: LegRow = (run-ready-probes [{ $timeout_probe } { $slow_ok } { $timeout_probe }] $no_wait)
assert ($recovered.ok and $recovered.name == "substrate")
assert equal $recovered.detail "ready ok db true embed true in 11200 ms [attempt 2/3]" "second-attempt success stops the fold before the third probe"

# Immediate readiness does not touch attempt 2 or 3 at all.
let instant: LegRow = (run-ready-probes [{ $slow_ok } { $timeout_probe } { $timeout_probe }] $no_wait)
assert $instant.ok
assert equal $instant.detail "ready ok db true embed true in 11200 ms"

# Persistent timeouts stay red and report the real transport reason, never a misleading "over 8 s".
let dead: LegRow = (run-ready-probes [{ $timeout_probe } { $timeout_probe } { $timeout_probe }] $no_wait)
assert (not $dead.ok)
assert ($dead.detail | str contains "not ready after 3 attempts")
assert ($dead.detail | str contains "timed out after 8005 ms")
assert (not ($dead.detail | str contains "over 8 s"))

# A 503 degraded body (kept via http get -e -f) surfaces checks.embed.detail, not a generic guess.
let embed_503_body: HttpBody = {status: "degraded", checks: {db: {ok: true}, embed: {ok: false, detail: "ProviderException: opencode/qwen3-embedding-8b HTTP 429 rate limit"}}}
let p503: Probe = (parse-ready-body 503 $embed_503_body 340)
assert ($p503.db_ok and (not $p503.embed_ok))
assert ($p503.reason | str contains "embed: ProviderException: opencode/qwen3-embedding-8b HTTP 429 rate limit")
let degraded_leg: LegRow = (run-ready-probes [{ $p503 } { $p503 } { $p503 }] $no_wait)
assert (not $degraded_leg.ok)
assert ($degraded_leg.detail | str contains "HTTP 503 status=degraded")
assert ($degraded_leg.detail | str contains "HTTP 429 rate limit")

# Non-record bodies (string error pages, null) parse without throwing incompatible_path_access.
let nf_probe: Probe = (parse-ready-body 404 "Not Found" 15)
assert ((not $nf_probe.db_ok) and (not $nf_probe.embed_ok))
assert ($nf_probe.reason | str contains "unexpected HTTP 404")
let null_probe: Probe = (parse-ready-body 200 null 5)
assert (not (classify-ready $null_probe 1 3).ok) "an unparsable body never classifies as green"

# Pending migrations with detail=null name the exact migrations instead of a blank reason.
let mig_body: HttpBody = {status: "degraded", checks: {db: {ok: false, detail: null, pending: ["0043_add_index"]}, embed: {ok: true}}}
let p_mig: Probe = (parse-ready-body 503 $mig_body 20)
assert equal $p_mig.reason "db: pending migrations 0043_add_index"

# --- below-gate / failing eval legs: never crash on empty stderr, keep stdout's report ---

# The 2026-12-27 crash input: shadow-eval exited 1 with empty stderr — must never throw type_mismatch.
assert equal (judge-failure-detail "" "" "below gate or failed") "below gate or failed"
assert equal (judge-failure-detail "" "   \n" "failed") "failed"

# Below-gate EvalReport JSON arrives on STDOUT, not stderr: summarize score/gate and first miss summary.
let shadow_obj: HttpBody = {
    suite: "shadow"
    passed: 2
    total: 3
    gate: 0.7
    ok: false
    cases: [
        {ok: true, summary: "good"}
        {ok: false, summary: "Line 1\nLine 2"}
    ]
}
let shadow_report: Line = ($shadow_obj | to json -r)
assert equal (judge-failure-detail $shadow_report "" "failed") "2/3 below gate 0.7: Line 1 Line 2"

# A failing case with null summary still produces a bounded non-empty reason.
let null_obj: HttpBody = {passed: 1, total: 2, gate: 0.7, cases: [{ok: false, summary: null}]}
let null_summary_report: Line = ($null_obj | to json -r)
assert equal (judge-failure-detail $null_summary_report "" "failed") "1/2 below gate 0.7: case failed"

# Usage-eval cases carry their reason in `failure` with summary null: the
# 2027-01-02 red showed only "case failed" until this field was read first.
let usage_obj: HttpBody = {passed: 0, total: 1, gate: 0.7, cases: [{ok: false, summary: null, failure: "no served chunk graded relevant"}]}
let usage_report: Line = ($usage_obj | to json -r)
assert equal (judge-failure-detail $usage_report "" "failed") "0/1 below gate 0.7: no served chunk graded relevant"

# A long judge summary stays bounded for the Telegram line.
let long_summary: Line = (0..399 | each { "a" } | str join "")
let long_obj: HttpBody = {passed: 1, total: 2, gate: 0.7, cases: [{ok: false, summary: $long_summary}]}
let long_report: Line = ($long_obj | to json -r)
assert ((judge-failure-detail $long_report "" "failed" | str length) <= 280)

# Hard crashes (non-JSON or plain-string stdout): last non-empty stderr line wins, then stdout, then fallback.
assert equal (judge-failure-detail "not json at all" "log line\nException: connection reset\n" "failed") "Exception: connection reset"
assert equal (judge-failure-detail "boom\n" "" "failed") "boom"
assert equal (judge-failure-detail "not json at all" "" "failed") "not json at all"

# And the leg fold keeps all legs and marks only the red one failing.
let verdict_with_red: VerdictRow = (night-verdict [(leg "substrate" true "ready ok") (leg "shadow-eval" false (judge-failure-detail $shadow_report "" "failed"))])
assert ((not $verdict_with_red.ok) and ($verdict_with_red.failing == ["shadow-eval"]))

# eval-numbers leg detail: never a bare "failed" when stderr names the error.
assert equal (numbers-detail 0 "") "ok"
assert equal (numbers-detail 1 "Error: nu::shell::cant_convert\n  x Can't convert to list") "exit 1: Error: nu::shell::cant_convert"
assert equal (numbers-detail 1 "") "exit 1: no stderr detail"

print "rag-nightly ok — key relay, two-axis scores, night verdict fold, memory probe detail, substrate retry + diagnostics, eval failure detail, numbers detail"
