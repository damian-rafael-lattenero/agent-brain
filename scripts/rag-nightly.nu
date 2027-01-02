#!/opt/homebrew/bin/nu
# rag-nightly.nu — the 04:00 RAG health loop: refresh the index from the
# corpus globs, then MEASURE the retrieval with the real-questions suite and
# leave the score in the ledger (and the log). A night that indexes without
# measuring cannot say whether the RAG got better or worse.
#
# The index agent (com.zcode.agent-brain-index) runs this. The score ALWAYS
# rides Telegram (one honest line — the daily quality heartbeat); a score
# below the suite's gate speaks LOUD with the misses. A failure in the eval
# leg does not fail the night — the ledger row is the record, the message is
# the alarm.
#
# aliases: strict

use /Users/lattenero/Scripts/lib/deploy.nu [announce announce-loud]
use /Users/lattenero/Scripts/nushell-fp/mods/proc.nu fold-stderr
use /Users/lattenero/Scripts/lib/log.nu [log-step]
use health-check.nu [checks brain-db]

export type BinPath = string
export type DockerPath = string
export type KeyPath = path
export type ApiKey = string
export type Text = string
export type Stamp = string
export type Count = int
export type Gate = float
export type OkFlag = bool
export type Misses = list<string>
export type MissesText = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type EvalScore = record<passed: Count, total: Count, gate: Gate, ok: OkFlag, misses: Misses>
export type LegName = string
export type LegDetail = string
export type LegNames = list<LegName>
export type NightLeg = record<name: LegName, ok: OkFlag, detail: LegDetail>
export type NightLegs = list<NightLeg>
export type NightVerdict = record<ok: OkFlag, passed: Count, total: Count, failing: LegNames>
export type LedgerPath = path
export type StateAnswer = record<postmaster_start: Text>
export type Moment = datetime
export type Texts = list<string>
export type PgProbe = record<leg: NightLeg, start: Text>
export type LayerResult = record<layer: Text, ok: OkFlag, detail: Text>
export type LayerResults = list<LayerResult>
export type MemoryProbe = record<hits: Count, error: Text>
export type Duration = duration
export type JobId = int
export type HttpStatus = int
export type ReadyProbe = record<kind: Text, http_status: HttpStatus, status: Text, db_ok: OkFlag, embed_ok: OkFlag, reason: Text, ms: Count>
export type ReadyDecision = record<done: OkFlag, ok: OkFlag, detail: LegDetail>
export type ReadyProbeFn = closure
export type ReadyGapFn = closure
export type ReadyProbeFns = list<ReadyProbeFn>
export type RuleWhen = closure
export type RuleRender = closure
export type RuleRow = record<when: RuleWhen, render: RuleRender>
export type RuleRows = list<RuleRow>
export type ReadyFold = record<attempt: Count, total: Count, done: OkFlag, leg: NightLeg>

# boundary: the eval report is untrusted CLI JSON; only its documented fields are read, with defaults.
export type ScoreAnswer = any

# boundary: HTTP answers (/ready, /rag/query, /memory/search, /memory/status, /bus/status, /health) are untrusted JSON; fields are read with defaults.
export type EndpointAnswer = any

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
# launchd's PATH (the plist) carries no /opt/homebrew/bin; the store export
# runs docker by absolute path so the English gate works under launchd too.
const DOCKER: DockerPath = "/opt/homebrew/bin/docker"

# launchd does not inherit the login shell: every CLI leg needs the embedding
# key from the same durable file used by serve-brain.nu and health-check.nu.
const KEY_FILE: KeyPath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

# The night's own records: the state remembers the postmaster start (a changed
# value means postgres restarted/crashed), the ledger keeps one JSON row a night.
const STATE: LedgerPath = "/Users/lattenero/.zcode/agent-brain/nightly-state.json"
const LEDGER: LedgerPath = "/Users/lattenero/.zcode/agent-brain/nightly-ledger.jsonl"

# The eval report's score as a tagged value: {passed, total, gate, ok, misses}
def read-score [stdout: Text]: nothing -> EvalScore {
    let parsed: ScoreAnswer = ($stdout | from json)
    let passed: Count = ($parsed.passed? | default 0)
    let total: Count = ($parsed.cases? | default [] | length)
    let gate: Gate = ($parsed.gate? | default 1.0)
    let misses: Misses = ($parsed.cases? | default []
        | where {|c| not ($c.ok? | default false) }
        | each {|c| ($c.id? | default '') }
        | where {|m| $m | is-not-empty })
    let ok: OkFlag = ($total > 0) and (($passed / $total) >= $gate)
    {passed: $passed, total: $total, gate: $gate, ok: $ok, misses: $misses}
}

# pure: the two measured axes as one honest Telegram line
export def score-line [embed: EvalScore, rerank: EvalScore]: nothing -> Text {
    $"embed ($embed.passed)/($embed.total) · rerank ($rerank.passed)/($rerank.total)"
}

# pure: the read-path embedding latency/timeout snapshot as one summary fragment
export def embed-read-line [stats: EndpointAnswer]: nothing -> Text {
    if ($stats | is-empty) { return "embed-read n/a" }
    let calls: Count = ($stats.calls? | default 0 | into int)
    let timeouts: Count = ($stats.timeouts? | default 0 | into int)
    if $calls == 0 { return "embed-read calls 0 timeouts 0" }
    let p50: Count = ($stats.p50Ms? | default 0 | into int)
    let p95: Count = ($stats.p95Ms? | default 0 | into int)
    $"embed-read p50 ($p50)ms p95 ($p95)ms calls ($calls) timeouts ($timeouts)"
}

# effect: HTTP — the live /health carries the read-path embedding snapshot
def fetch-embed-read []: nothing -> EndpointAnswer {
    log-step "embed-read: GET /health"
    let h: EndpointAnswer = (try { http get -m 5sec http://127.0.0.1:8765/health } catch { null })
    if $h == null { null } else { ($h | get -o embedRead | default null) }
}

# pure: the night is green only when both axes pass their gate
export def night-ok [embed: EvalScore, rerank: EvalScore]: nothing -> OkFlag {
    ($embed.ok and $rerank.ok)
}

# pure: one measured leg as a value
export def leg [name: LegName, ok: OkFlag, detail: LegDetail]: nothing -> NightLeg {
    {name: $name, ok: $ok, detail: $detail}
}

# pure: the night's legs folded into one verdict — any red leg reddens the night
export def night-verdict [legs: NightLegs]: nothing -> NightVerdict {
    let passed: Count = ($legs | where {|l| $l.ok} | length)
    let total: Count = ($legs | length)
    let failing: LegNames = ($legs | where {|l| not $l.ok} | each {|l| $l.name})
    {ok: ($total > 0 and $passed == $total), passed: $passed, total: $total, failing: $failing}
}

# pure: the verdict as the one line the owner reads
export def night-line [verdict: NightVerdict]: nothing -> Text {
    if $verdict.ok {
        $"🌙 brain nightly: ($verdict.passed)/($verdict.total) layers ✅"
    } else {
        $"🌙 brain nightly: ($verdict.passed)/($verdict.total) layers — red: ($verdict.failing | str join ', ')"
    }
}

export def read-embedding-key [key_file: KeyPath]: nothing -> ApiKey {
    if not ($key_file | path exists) { return "" }
    open --raw $key_file | str trim
}

# The English gate (ADR-009): export the store and flag Spanish prose in the
# index. Returns its leg so the night's verdict owns the alarm.
def english-gate []: nothing -> NightLeg {
    let db: Text = (brain-db)
    log-step "english gate: exporting documents"
    let docExport: ShellRun = (
        "SELECT row_to_json(t) FROM (SELECT id, source, uri, length(content) AS bytes, left(content, 40000) AS sample FROM documents ORDER BY id) t"
        | ^$DOCKER exec -i agent-brain-pg psql -U brain -d $db -At -f - | complete
    )
    if $docExport.exit_code != 0 {
        print (fold-stderr $docExport | str substring 0..300)
        return (leg "english" false $"docs export failed: ($docExport.stderr | lines | last)")
    }
    let docs: Count = ($docExport.stdout | lines | length)
    log-step $"english gate: exported ($docs) docs"
    $docExport.stdout | save --force /tmp/rag-nightly-docs.jsonl
    log-step "english gate: running rag-english-check"
    let english: ShellRun = (^$nu.current-exe /Users/lattenero/Scripts/scripts/rag-english-check.nu /tmp/rag-nightly-docs.jsonl --check --out /tmp/rag-nightly-non-english.tsv | complete)
    print $"english check: exit ($english.exit_code)"
    if $english.exit_code != 0 {
        return (leg "english" false "Spanish prose reached the index — /tmp/rag-nightly-non-english.tsv")
    }
    (leg "english" true "no non-English rows")
}

# pure: a failed eval's score value (zero cases, gate red)
def failed-score [gate: Gate]: nothing -> EvalScore {
    {passed: 0, total: 0, gate: $gate, ok: false, misses: []}
}

const EVAL_DETAIL_CAP: Count = 280

# pure: the last non-blank line, bounded — indexes via get so an empty list can NEVER return nothing
def last-nonempty-line [text: Text, fallback: Text]: nothing -> Text {
    let non_empty: Texts = ($text | lines | each {|l| $l | str trim } | where {|l| $l | is-not-empty })
    if ($non_empty | is-empty) { return $fallback }
    ($non_empty | get (($non_empty | length) - 1) | str substring 0..($EVAL_DETAIL_CAP - 1))
}

# pure: first non-blank line, bounded — indexes via get so an empty list NEVER returns nothing
def first-nonempty-line [text: Text, fallback: Text]: nothing -> Text {
    let non_empty: Texts = ($text | lines | each {|l| $l | str trim } | where {|l| $l | is-not-empty })
    if ($non_empty | is-empty) { return $fallback }
    ($non_empty | get 0 | str substring 0..($EVAL_DETAIL_CAP - 1))
}

# pure: the eval-numbers leg's detail — on failure its first stderr line (e.g. Error: nu::shell::...)
# instead of a bare "failed" (2026-12-29 Telegram gave no hint of the cant_convert crash).
export def numbers-detail [exit_code: Count, stderr: Text]: nothing -> Text {
    if $exit_code == 0 { return "ok" }
    let reason: Text = (first-nonempty-line $stderr "no stderr detail")
    $"exit ($exit_code): ($reason)" | str substring 0..($EVAL_DETAIL_CAP - 1)
}

# pure: first non-empty text among candidates, else fallback
def first-nonempty-text [texts: Texts, fallback: Text]: nothing -> Text {
    let hits: Texts = ($texts | where {|t| $t | is-not-empty })
    if ($hits | is-empty) { return $fallback }
    ($hits | get 0)
}

# pure: one failing case's short reason — the case's own failure field first
# (usage-eval writes "no served chunk graded relevant" there; the 2027-01-02 red
# showed only "case failed" because summary was null), then the judge summary,
# else the generic label. Newlines folded for the one-line alarm.
def case-fail-reason [c: EndpointAnswer]: nothing -> Text {
    let failure: Text = (try { $c.failure | default "" | into string } catch { "" } | str replace --all (char newline) " " | str trim)
    if ($failure | is-not-empty) { return $failure }
    let summary: Text = (try { $c.summary | default "" | into string } catch { "" } | str replace --all (char newline) " " | str trim)
    if ($summary | is-not-empty) { return $summary }
    "case failed"
}

# pure: score head plus the first failure reason when present
def with-first-fail [head: Text, fails: Texts]: nothing -> Text {
    if ($fails | is-empty) { return $head }
    $"($head): ($fails | get 0)"
}

# pure: a parsed EvalReport's non-zero-exit detail ("2/3 below gate 0.7: <first miss summary>"), bounded
def report-fail-detail [passed: Count, total: Count, gate: Gate, cases: EndpointAnswer]: nothing -> Text {
    let fails: Texts = (try { $cases | where {|c| not ($c.ok? | default false) } | each {|c| case-fail-reason $c } } catch { [] })
    let detail: Text = (with-first-fail $"($passed)/($total) below gate ($gate)" $fails)
    $detail | str substring 0..($EVAL_DETAIL_CAP - 1)
}

# pure: why usage/shadow exited non-zero — an EvalReport JSON on stdout (below gate: exit 1 by design
# with empty stderr), else the last stderr/stdout line, else fallback. The old `stderr | lines | last`
# bound to Text crashed with type_mismatch on an empty stderr BEFORE writing the ledger or Telegram.
export def judge-failure-detail [stdout: Text, stderr: Text, fallback: Text]: nothing -> Text {
    let parsed: EndpointAnswer = (try { $stdout | from json } catch { null })
    let passed: Count = (try { $parsed.passed | into int } catch { -1 })
    let total: Count = (try { $parsed.total | into int } catch { -1 })
    let gate: Gate = (try { $parsed.gate | into float } catch { -1.0 })
    if ($passed >= 0) and ($total > 0) and ($gate >= 0.0) { return (report-fail-detail $passed $total $gate $parsed.cases) }
    let from_err: Text = (last-nonempty-line $stderr "")
    let from_out: Text = (last-nonempty-line $stdout "")
    first-nonempty-text [$from_err $from_out $fallback] $fallback
}

# pure: a leg's check mark in the night's log
export def ok-mark [ok: OkFlag]: nothing -> Text {
    if $ok { "✓" } else { "✗" }
}

const READY_URL: Text = "http://127.0.0.1:8765/ready"
# /ready runs provider.health() (a real remote opencode/qwen3-embedding-8b call)
# under http_timeout_s (60 s), while the brain's own read deadline is 30 s and
# the read-path embed p95 tail reached 8–14 s across the December ledgers. The
# old single 8 s client cut turned a transient remote latency spike into a red
# substrate leg (27/12 at 04:10:34: cut at 8005 ms while postgres, health 9/9,
# rag-e2e (10.8 s) and memory-e2e (8.8 s) all proved the stack was serving).
const READY_ATTEMPT_TIMEOUT: Duration = 30sec
const READY_MAX_ATTEMPTS: Count = 3

# pure: the first matching rule row — the caller runs ONLY the winner's thunk
def pick-rule [rules: RuleRows]: nothing -> RuleRow {
    ($rules | where {|r| do $r.when } | first)
}

# pure: why an HTTP GET threw — nu's timeout msg is only "I/O error"; debug names TimedOut
export def transport-reason [msg: Text, debug: Text, ms: Count]: nothing -> Text {
    let clean: Text = ($debug | str replace --all (char newline) " " | str trim)
    let rules: RuleRows = [
        {when: {|| $clean | str contains "TimedOut"}, render: {|| $"timed out after ($ms) ms"}}
        {when: {|| $clean | str contains "ConnectionRefused"}, render: {|| $"connection refused after ($ms) ms"}}
        {when: {|| true}, render: {|| (if ($clean | is-empty) { $msg } else { $"($msg) [($clean | str substring 0..159)]" })}}
    ]
    let hit: RuleRow = (pick-rule $rules)
    do $hit.render
}

# pure: the db failure reason from a parsed /ready body (detail, else pending migrations, else ping/dim)
def db-reason [body: EndpointAnswer]: nothing -> Text {
    let detail: Text = (try { $body.checks.db.detail | into string } catch { "" } | default "")
    let pending: Texts = (try { $body.checks.db.pending | default [] | each {|p| $p | into string } } catch { [] })
    let rules: RuleRows = [
        {when: {|| ($detail | is-not-empty) and ($detail != "null")}, render: {|| $"db: ($detail)"}}
        {when: {|| $pending | is-not-empty}, render: {|| $"db: pending migrations ($pending | str join ', ')"}}
        {when: {|| true}, render: {|| "db: check failed (ping or embed_dim mismatch)"}}
    ]
    let hit: RuleRow = (pick-rule $rules)
    do $hit.render
}

# pure: the embed failure reason from a parsed /ready body
def embed-reason [body: EndpointAnswer]: nothing -> Text {
    let detail: Text = (try { $body.checks.embed.detail | into string } catch { "" } | default "")
    if ($detail | is-not-empty) and ($detail != "null") { return $"embed: ($detail)" }
    "embed: probe failed"
}

# pure (on already-fetched bytes): parse one HTTP answer ONCE into typed fields — never throws on non-record bodies
export def parse-ready-body [http_status: HttpStatus, body: EndpointAnswer, ms: Count]: nothing -> ReadyProbe {
    let status: Text = (try { $body.status | into string } catch { "" } | default "")
    let db_ok: OkFlag = (try { $body.checks.db.ok | into bool } catch { false })
    let embed_ok: OkFlag = (try { $body.checks.embed.ok | into bool } catch { false })
    let parts: Texts = ([
        (if ($status | is-empty) { $"unexpected HTTP ($http_status) body without readiness status" } else { "" })
        (if ($status | is-empty) or $db_ok { "" } else { db-reason $body })
        (if ($status | is-empty) or $embed_ok { "" } else { embed-reason $body })
    ] | where {|p| $p | is-not-empty })
    let reason: Text = (if ($parts | is-empty) { $"status ($status) over HTTP ($http_status)" } else { $parts | str join "; " })
    {kind: "answered", http_status: $http_status, status: $status, db_ok: $db_ok, embed_ok: $embed_ok, reason: $reason, ms: $ms}
}

# pure: a short one-line summary of a probe outcome (healthy or failed)
export def ready-summary [outcome: ReadyProbe]: nothing -> Text {
    if $outcome.kind == "transport" { return $outcome.reason }
    let st: Text = (if ($outcome.status | is-empty) { "?" } else { $outcome.status })
    if ($outcome.reason | is-empty) { return $"HTTP ($outcome.http_status) status=($st)" }
    $"HTTP ($outcome.http_status) status=($st): ($outcome.reason)"
}

# pure: one probe outcome + attempt position -> stop (with the leg's detail) or retry
export def classify-ready [outcome: ReadyProbe, attempt: Count, max_attempts: Count]: nothing -> ReadyDecision {
    let summary: Text = (ready-summary $outcome)
    let rules: RuleRows = [
        {when: {|| $outcome.kind == "answered" and $outcome.http_status == 200 and $outcome.status == "ok" and $outcome.db_ok and $outcome.embed_ok},
         render: {||
             let suffix: Text = (if $attempt > 1 { $" [attempt ($attempt)/($max_attempts)]" } else { "" })
             {done: true, ok: true, detail: $"ready ok db true embed true in ($outcome.ms) ms($suffix)"}
         }}
        {when: {|| $attempt < $max_attempts},
         render: {|| {done: false, ok: false, detail: $"attempt ($attempt)/($max_attempts) not ready: ($summary)"}}}
        {when: {|| true},
         render: {|| {done: true, ok: false, detail: $"GET /ready not ready after ($attempt) attempts with budget ($READY_ATTEMPT_TIMEOUT) each: ($summary)"}}}
    ]
    let hit: RuleRow = (pick-rule $rules)
    do $hit.render
}

# effect (on the injected thunks): one fold step — once done, remaining attempt thunks are never evaluated
def step-ready [p: ReadyProbeFn, gap: ReadyGapFn, acc: ReadyFold]: nothing -> ReadyFold {
    if $acc.done { return $acc }
    let attempt: Count = ($acc.attempt + 1)
    let outcome: ReadyProbe = (do $p)
    let decision: ReadyDecision = (classify-ready $outcome $attempt $acc.total)
    if not $decision.done {
        log-step $"substrate: ($decision.detail)"
        do $gap $attempt
    }
    {attempt: $attempt, total: $acc.total, done: $decision.done, leg: (leg "substrate" $decision.ok $decision.detail)}
}

# effect: bounded retry as a fold over lazy attempt thunks (no mut, no while) — green on the first ready answer
export def run-ready-probes [probes: ReadyProbeFns, gap: ReadyGapFn]: nothing -> NightLeg {
    let init: ReadyFold = {attempt: 0, total: ($probes | length), done: false, leg: (leg "substrate" false "not probed")}
    let final: ReadyFold = ($probes | reduce -f $init {|p, acc| step-ready $p $gap $acc })
    $final.leg
}

# effect: event-bound backoff gap — silent timer job + job recv --timeout (lib/retry.nu's exact law), never sleep
def await-ready-gap [attempt: Count]: nothing -> nothing {
    let gap: Duration = ($attempt * 2sec)
    log-step $"substrate: next readiness attempt in ($gap)"
    let timer: JobId = (job spawn --auto-kill { try { job recv --timeout 1day } catch { } })
    try { job recv --timeout $gap } catch { }
    try { job kill $timer } catch { }
}

# effect: HTTP — one real GET /ready (with -e -f so a 503's diagnostic JSON body is KEPT, never thrown away)
def probe-ready-http []: nothing -> ReadyProbe {
    let t0: Count = (date now | into int)
    try {
        let r: EndpointAnswer = (http get -e -f -m $READY_ATTEMPT_TIMEOUT $READY_URL)
        parse-ready-body ($r.status | into int) $r.body (((date now | into int) - $t0) // 1_000_000)
    } catch {|err|
        let ms: Count = (((date now | into int) - $t0) // 1_000_000)
        let msg: Text = (try { $err.msg | into string } catch { "http get failed" })
        let debug: Text = (try { $err.debug | into string } catch { "" })
        {kind: "transport", http_status: -1, status: "", db_ok: false, embed_ok: false, reason: (transport-reason $msg $debug $ms), ms: $ms}
    }
}

# effect: HTTP — /ready substrate verdict (pg + migrations + real embed probe), up to 3 attempts of 30 s
export def leg-ready []: nothing -> NightLeg {
    log-step $"substrate: GET /ready — up to ($READY_MAX_ATTEMPTS) attempts of ($READY_ATTEMPT_TIMEOUT) each"
    let probes: ReadyProbeFns = (1..$READY_MAX_ATTEMPTS | each {|_n| { probe-ready-http } })
    run-ready-probes $probes {|attempt| await-ready-gap $attempt }
}

# effect: docker+psql — the database's own uptime and connection headroom, plus
# the postmaster start against last night's (a changed value is a restart/crash).
def leg-postgres [previous: Text]: nothing -> PgProbe {
    let db: Text = (brain-db)
    log-step "postgres: probing uptime and connections"
    let q: ShellRun = (
        "SELECT pg_postmaster_start_time()::text || '|' || (SELECT count(*) FROM pg_stat_activity) || '|' || (SELECT setting FROM pg_settings WHERE name = 'max_connections')"
        | ^$DOCKER exec -i agent-brain-pg psql -U brain -d $db -At -f - | complete
    )
    if $q.exit_code != 0 {
        return {leg: (leg "postgres" false $"psql failed: ($q.stderr | lines | last)"), start: $previous}
    }
    let start: Text = ($q.stdout | str trim | split row '|' | get 0)
    let active: Count = ($q.stdout | str trim | split row '|' | get 1 | into int)
    let max: Count = ($q.stdout | str trim | split row '|' | get 2 | into int)
    let restarted: OkFlag = ($previous | is-not-empty) and ($previous != $start)
    let headroom: OkFlag = ($active * 5 < $max * 4)
    let ok: OkFlag = (not $restarted) and $headroom
    let note: Text = (if $restarted { $"restarted since last night, was ($previous) — " } else { "" })
    {leg: (leg "postgres" $ok $"($note)up since ($start), connections ($active)/($max)"), start: $start}
}

# effect: HTTP — the production retrieval edge with a real query under 15 s
def leg-rag []: nothing -> NightLeg {
    log-step "rag-e2e: POST /rag/query under 15 s"
    let body: Text = ({"query": "nushell job recv timeout", "k": 3} | to json -r)
    let t0: Count = (date now | into int)
    let hits: Count = (try {
        let r: EndpointAnswer = (http post -m 15sec --content-type application/json http://127.0.0.1:8765/rag/query $body)
        ($r | get -o hits | default [] | length)
    } catch { -1 })
    let ms: Count = (((date now | into int) - $t0) // 1_000_000)
    let detail: Text = (if $hits < 0 { "/rag/query failed or exceeded 15 s" } else { $"($hits) hits in ($ms) ms" })
    (leg "rag-e2e" ($hits > 0) $detail)
}

const MEMORY_ERROR_CAP: Count = 240

# pure: the memory probe's outcome as one bounded, single-line Telegram detail
export def memory-detail [outcome: MemoryProbe, ms: Count]: nothing -> Text {
    if $outcome.hits < 0 {
        let reason: Text = ($outcome.error | lines | str join " " | str trim | str substring 0..($MEMORY_ERROR_CAP - 1))
        $"/memory/search failed in ($ms) ms: ($reason)"
    } else {
        $"($outcome.hits) memories in ($ms) ms"
    }
}

# effect: HTTP — the production memory read edge with a real query under 15 s
def leg-memory []: nothing -> NightLeg {
    log-step "memory-e2e: POST /memory/search under 15 s"
    let body: Text = ({"query": "kap functional design", "k": 2} | to json -r)
    let t0: Count = (date now | into int)
    let outcome: MemoryProbe = (try {
        let r: EndpointAnswer = (http post -m 15sec --content-type application/json http://127.0.0.1:8765/memory/search $body)
        {hits: ($r | get -o memories | default [] | length), error: ""}
    } catch {|err| {hits: -1, error: $err.msg} })
    let ms: Count = (((date now | into int) - $t0) // 1_000_000)
    let detail: Text = (memory-detail $outcome $ms)
    (leg "memory-e2e" ($outcome.hits > 0) $detail)
}

# effect: HTTP+docker — the learning pipeline's health: the worker's beat, the
# turn backlog, the embed breaker, and turns older than 2 h still unburned.
def leg-learning []: nothing -> NightLeg {
    log-step "learning: probing /health, /memory/status and the stale backlog"
    let h: EndpointAnswer = (try { http get -m 5sec http://127.0.0.1:8765/health } catch { null })
    if $h == null { return (leg "learning" false "/health unreachable") }
    let beat: Count = (try { ($h | get -o workers | default [] | where name == "memory-worker" | get 0 | get heartbeatAgeMs | into int) } catch { -1 })
    let s: EndpointAnswer = (try { http get -m 5sec http://127.0.0.1:8765/memory/status } catch { null })
    let pending: Count = (if $s == null { -1 } else { ($s | get -o pendingTurns | default (-1) | into int) })
    let breaker: Text = (if $s == null { "unreachable" } else { ($s | get -o breaker | default "unknown" | into string) })
    let db: Text = (brain-db)
    log-step "learning: counting stale pending turns"
    let stale: ShellRun = (
        "SELECT count(*) FROM bus_events WHERE kind = 'turn.completed' AND memory_at IS NULL AND ts < now() - interval '2 hours'"
        | ^$DOCKER exec -i agent-brain-pg psql -U brain -d $db -At -f - | complete
    )
    let stale_count: Count = (if $stale.exit_code == 0 { (try { ($stale.stdout | str trim | into int) } catch { -1 }) } else { -1 })
    let ok: OkFlag = ($beat >= 0) and ($beat <= 120000) and ($pending >= 0) and ($pending <= 50) and ($breaker != "Open") and ($stale_count == 0)
    (leg "learning" $ok $"worker beat ($beat) ms, backlog ($pending), breaker ($breaker), stale over 2h ($stale_count)")
}

# effect: HTTP — the bus tailer's lag and heartbeat
def leg-bus []: nothing -> NightLeg {
    log-step "bus: GET /bus/status"
    let b: EndpointAnswer = (try { http get -m 5sec http://127.0.0.1:8765/bus/status } catch { null })
    if $b == null { return (leg "bus" false "/bus/status unreachable") }
    let lag: Count = ($b | get -o lagBytes | default (-1) | into int)
    let beat: Count = ($b | get -o heartbeatAgeMs | default (-1) | into int)
    let restarts: Count = ($b | get -o restarts | default 0 | into int)
    let ok: OkFlag = ($lag == 0) and ($beat >= 0) and ($beat < 60000)
    (leg "bus" $ok $"lag ($lag) bytes, beat ($beat) ms, restarts ($restarts)")
}

# effect: in-process — the same layers the sentinel runs every 2 minutes
def leg-health []: nothing -> NightLeg {
    log-step "health: running the sentinel layers"
    let results: LayerResults = (checks | each {|c|
        let r: EndpointAnswer = (try { do $c.f } catch {|err| {ok: false, detail: $"exception: ($err.msg)"}})
        {
            layer: ($c.layer | into string)
            ok: (try { $r.ok } catch { false })
            detail: (try { $r.detail | into string } catch { "?" })
        }
    })
    let total: Count = ($results | length)
    let bad: Texts = ($results | where {|r| not $r.ok} | each {|r| $"($r.layer): ($r.detail)"})
    if ($bad | is-empty) { return (leg "health" true $"($total) layers ok") }
    (leg "health" false ($bad | str join " | "))
}

def main []: nothing -> nothing {
    let embedding_key: ApiKey = (read-embedding-key $KEY_FILE)
    if ($embedding_key | is-not-empty) {
        load-env {OPENCODE_API_KEY: $embedding_key, GLM_API_KEY: $embedding_key}
    }

    let stamp: Stamp = (date now | format date '%Y-%m-%d %H:%M')
    print $"== rag-nightly ($stamp) =="

    # The CURATED layer first (corpus.txt: the KB notes, the Scripts hub, the
    # deploy scripts) — this is the line the header always claimed and the
    # body never ran: only index-repos was refreshed, so a note committed to
    # nushell-kb/notes stayed invisible until someone ran `index` by hand
    # (measured 24/11: the day's traps note was missing after a commit + a
    # nightly). Both legs are incremental; each reports its own exit.
    log-step "index: running the curated index"
    let curated: ShellRun = (do { ^$BIN index } | complete)
    print $"index corpus.txt: exit ($curated.exit_code)"
    if $curated.exit_code != 0 {
        print (fold-stderr $curated | str substring 0..400)
    }
    let curatedLeg: NightLeg = (leg "index-curated" ($curated.exit_code == 0) (if $curated.exit_code == 0 { "indexed" } else { "index (corpus.txt) failed" }))

    log-step "index: running index-repos"
    let index: ShellRun = (do { ^$BIN index-repos } | complete)
    print $"index-repos: exit ($index.exit_code)"
    if $index.exit_code != 0 {
        print (fold-stderr $index | str substring 0..400)
    }
    let reposLeg: NightLeg = (leg "index-repos" ($index.exit_code == 0) (if $index.exit_code == 0 { "indexed" } else { "index-repos failed" }))

    let englishLeg: NightLeg = (english-gate)

    log-step "eval: running real-questions (embed axis)"
    let eval: ShellRun = (do { ^$BIN eval --suite real-questions } | complete)
    print $"eval real-questions: exit ($eval.exit_code)"
    if $eval.exit_code != 0 { print (fold-stderr $eval | str substring 0..400) }
    let score: EvalScore = (if $eval.exit_code == 0 { read-score $eval.stdout } else { failed-score 0.8 })
    print $"score embed-axis: ($score.passed)/($score.total) gate ($score.gate) ok=($score.ok)"

    # The PRODUCTION axis: the server runs the listwise chat rerank, so the bare
    # embed score measures a pipeline production does not serve.
    log-step "eval: running real-questions --rerank (production axis)"
    let rerank: ShellRun = (do { ^$BIN eval --suite real-questions --rerank } | complete)
    print $"eval real-questions --rerank: exit ($rerank.exit_code)"
    if $rerank.exit_code != 0 { print (fold-stderr $rerank | str substring 0..300) }
    let rerankScore: EvalScore = (if $rerank.exit_code == 0 { read-score $rerank.stdout } else { failed-score $score.gate })
    print $"score rerank-axis: ($rerankScore.passed)/($rerankScore.total) gate ($rerankScore.gate) ok=($rerankScore.ok)"

    # Go has its own live suite (128 cases, gate 0.8); one production-axis leg
    # keeps the 04:00 night bounded (~21 min) while still gating Go recall.
    log-step "eval: running go-recall --rerank (production Go axis)"
    let goEval: ShellRun = (do { ^$BIN eval --suite go-recall --rerank } | complete)
    print $"eval go-recall --rerank: exit ($goEval.exit_code)"
    if $goEval.exit_code != 0 { print (fold-stderr $goEval | str substring 0..300) }
    let goScore: EvalScore = (try { read-score $goEval.stdout } catch { failed-score 0.8 })
    print $"score go-axis: ($goScore.passed)/($goScore.total) gate ($goScore.gate) ok=($goScore.ok)"

    log-step "eval: running usage-eval"
    let usage: ShellRun = (do { ^$BIN usage-eval } | complete)
    print $"usage-eval: exit ($usage.exit_code)"
    if $usage.exit_code != 0 { print (judge-failure-detail $usage.stdout $usage.stderr "usage-eval failed") }

    log-step "eval: running shadow-eval"
    let shadow: ShellRun = (do { ^$BIN shadow-eval } | complete)
    print $"shadow-eval: exit ($shadow.exit_code)"
    if $shadow.exit_code != 0 { print (judge-failure-detail $shadow.stdout $shadow.stderr "below gate or failed") }

    log-step "eval: running eval-numbers"
    let numbers: ShellRun = (do { ^$nu.current-exe /Users/lattenero/Scripts/scripts/eval-numbers.nu } | complete)
    print $"eval-numbers: exit ($numbers.exit_code)"
    if $numbers.exit_code != 0 { print (fold-stderr $numbers | str substring 0..300) }

    # production-recall is SHIPPED but NOT nightly yet (the brain-instrument
    # unit's find, measured live 30/11): its 41 expected uris are the FIXTURE
    # basenames, and the production corpus holds none of them — the knowledge
    # is real (the 727001 fact lives in Config.kt and ADR 0007) but under other
    # document names, so the first live run scored 0/41 with plausible top
    # hits. The ground truth needs a remap to the real docs before this leg
    # earns a nightly alarm; for now `agent-brain eval --suite
    # production-recall` stays a manual probe.

    let previous: EndpointAnswer = (try { open --raw $STATE | from json } catch { null })
    let previousStart: Text = (if $previous == null { "" } else { ($previous | get -o postmaster_start | default "" | into string) })
    let pg: PgProbe = (leg-postgres $previousStart)
    let readyLeg: NightLeg = (leg-ready)
    let ragLeg: NightLeg = (leg-rag)
    let memoryLeg: NightLeg = (leg-memory)
    let learningLeg: NightLeg = (leg-learning)
    let busLeg: NightLeg = (leg-bus)
    let healthLeg: NightLeg = (leg-health)
    let embedRead: EndpointAnswer = (fetch-embed-read)
    let embedReadLine: Text = (embed-read-line $embedRead)

    let embedDetail: Text = $"($score.passed)/($score.total) gate ($score.gate)"
    let rerankDetail: Text = $"($rerankScore.passed)/($rerankScore.total) gate ($rerankScore.gate)"
    let goDetail: Text = $"($goScore.passed)/($goScore.total) gate ($goScore.gate)"
    let usageDetail: Text = (if $usage.exit_code == 0 { "ok" } else { judge-failure-detail $usage.stdout $usage.stderr "failed" })
    let shadowDetail: Text = (if $shadow.exit_code == 0 { "ok" } else { judge-failure-detail $shadow.stdout $shadow.stderr "below gate or failed" })
    let numbersDetail: Text = (numbers-detail $numbers.exit_code $numbers.stderr)
    let evalLegs: NightLegs = [
        (leg "eval-embed" $score.ok $embedDetail)
        (leg "eval-rerank" $rerankScore.ok $rerankDetail)
        (leg "eval-go" $goScore.ok $goDetail)
        (leg "usage-eval" ($usage.exit_code == 0) $usageDetail)
        (leg "shadow-eval" ($shadow.exit_code == 0) $shadowDetail)
        (leg "eval-numbers" ($numbers.exit_code == 0) $numbersDetail)
    ]
    let canaryLegs: NightLegs = [$curatedLeg $reposLeg $englishLeg $pg.leg $readyLeg $ragLeg $memoryLeg $learningLeg $busLeg $healthLeg]
    let allLegs: NightLegs = ($canaryLegs ++ $evalLegs)
    let verdict: NightVerdict = (night-verdict $allLegs)

    $allLegs | each {|l|
        let mark: Text = (ok-mark $l.ok)
        print $"($mark) ($l.name): ($l.detail)"
    }
    print $embedReadLine
    print $"verdict: ($verdict.passed)/($verdict.total) ok=($verdict.ok)"

    let state: StateAnswer = {postmaster_start: $pg.start}
    log-step $"nightly state: postmaster ($pg.start)"
    $state | to json | save --force $STATE

    let row: Text = ({
        at: (date now | format date '%FT%T%:z')
        ok: $verdict.ok
        passed: $verdict.passed
        total: $verdict.total
        failing: $verdict.failing
        embed: {passed: $score.passed, total: $score.total, ok: $score.ok}
        rerank: {passed: $rerankScore.passed, total: $rerankScore.total, ok: $rerankScore.ok}
        go: {passed: $goScore.passed, total: $goScore.total, ok: $goScore.ok}
        embed_read: $embedRead
        legs: $allLegs
    } | to json -r)
    log-step $"nightly ledger: appending to ($LEDGER)"
    (($row) + (char newline)) | save --append $LEDGER

    let scores: Text = (score-line $score $rerankScore)
    let headline: Text = (night-line $verdict)
    let msg: Text = $"($headline) · ($scores) · ($embedReadLine)"
    log-step "announce: sending the night's verdict"
    if $verdict.ok {
        announce $msg
    } else {
        let red: Text = ($allLegs | where {|l| not $l.ok} | each {|l| $"($l.name): ($l.detail)"} | str join " | ")
        announce-loud $"<b>($headline)</b> · ($scores) · ($embedReadLine) — ($red)"
    }
}
