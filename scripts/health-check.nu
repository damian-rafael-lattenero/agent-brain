#!/Users/lattenero/.local/bin/nu-nightly
# health-check.nu — the whole stack's verdict in one screen.
# Layers: launchd (boot chain) → colima → containers → brain serve → ollama →
# RAG → memory. Check names, details and hints are the owner-facing report and
# the Telegram alert text, so they are English like the rest of the fleet.
# Usage: nu ~/Projects/agent-brain/scripts/health-check.nu
# Doctrine: complete for externals, try/catch for recoverables, zero sleeps.
#
# aliases: strict

export type BinPath = string
export type KeyPath = string
export type ApiKey = string
export type CliArg = string
export type CliArgs = list<CliArg>
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>
export type AgentRow = record<pid: string, exit: string, label: string>
export type AgentRows = table<pid: string, exit: string, label: string>
export type NeedLabels = list<string>
export type MissingLabels = list<string>
export type ContainerRow = record<name: string, status: string>
export type ContainerRows = table<name: string, status: string>
export type HttpHealth = record<status: string>
export type WorkerRow = record<name: string, restarts: int, heartbeatAgeMs: int>
export type WorkerRows = list<WorkerRow>
type MaybeWorker = oneof<WorkerRow, nothing>
export type TagModel = record<name: string>
export type TagsAnswer = record<models: list<TagModel>>
export type ChatBody = string
export type ChatProbe = record<answer: string, ok: bool>
export type StartedAt = datetime
export type Took = duration
export type ChatOkFlag = bool
export type DetailText = string
export type DateText = string
export type Age = duration
export type CheckVerdict = record<ok: bool, detail: string, hint: string>
export type LayerCheck = record<layer: string, check: string, f: closure>
export type LayerChecks = list<LayerCheck>
export type DetailRule = record<when: closure, render: closure>
export type DetailRules = list<DetailRule>
export type ResultRow = record<layer: string, check: string, status: string, detail: string, hint: string>
export type ResultRows = table<layer: string, check: string, status: string, detail: string, hint: string>
export type Count = int
type PendingTurns = int
type BreakerState = string
type MemoryPipelineStatus = record<pendingTurns: PendingTurns, breaker: BreakerState>
export type Clock = datetime
export type DbName = string
export type PathEntries = list<string>
export type StderrText = string
export type StderrLines = list<string>

const BIN: BinPath = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: KeyPath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

# launchd runs the nightly with PATH=/usr/bin:/bin:... — no homebrew. colima
# shells out to limactl and the container/index checks call docker by name,
# so this module owns the PATH edge once for every caller (nightly, sentinel
# and a direct run), instead of each launcher repeating the append.
export-env {
    let need: PathEntries = ["/opt/homebrew/bin" "/usr/local/bin"]
    $env.PATH = ($env.PATH | append ($need | where {|p| $p not-in $env.PATH}))
}

# The CLI checks need the embedding key: a launchd context carries no env, so
# read the durable file per call (serve-brain.nu's relay, same secret).
def cli [args: CliArgs]: nothing -> ShellRun {
    let key: ApiKey = (if ($KEY_FILE | path exists) { open --raw $KEY_FILE | str trim } else { "" })
    with-env {OPENCODE_API_KEY: $key, GLM_API_KEY: $key} { run-external $BIN ...$args | complete }
}

# The database the brain ACTUALLY uses — config-overridable, and the legacy
# `agent_brain` was abandoned for `agent_brain_go_qwen`: every check must read
# the same DB the service does, never a hardcoded name (measured 10/12: the
# freshness layer queried the abandoned DB and red-alarmed on a wrong table).
export def brain-db []: nothing -> DbName {
    let r: ShellRun = (cli ["config"])
    if $r.exit_code != 0 {
        error make {msg: $"agent-brain config failed: ($r.stderr | lines | last)"}
    }
    $r.stdout | from json | get pg_url | split row '/' | last
}

# The launchd layers absent from the loaded agents (compared by exact label).
export def missing-labels [rows: AgentRows, need: NeedLabels]: nothing -> MissingLabels {
    $need | where {|n| ($rows | where label == $n | length) == 0 }
}

# The agent-brain containers that are NOT healthy: the brain's own family only.
# The marker is the exact "(healthy)": a bare `!~ 'healthy'` also swallowed
# "(unhealthy)" and reported a sick container as healthy (found by its unit
# test, 6/12 — the same trap the ollama chat probe was born from).
export def unhealthy-containers [rows: ContainerRows]: nothing -> ContainerRows {
    $rows | where name =~ '^agent-brain' | where status !~ '\(healthy\)'
}

# The chat probe is healthy only when it answered inside the latency budget.
export def chat-ok [probe: ChatProbe, took: Took]: nothing -> ChatOkFlag {
    ($probe.ok and ($took < 15sec))
}

# The chat detail: DOWN, then SLOW, then the model count — precedence in order.
export def chat-detail [probe: ChatProbe, took: Took, models: Count]: nothing -> DetailText {
    let healthy: ChatOkFlag = (chat-ok $probe $took)
    if not $probe.ok { return $"chat DOWN: ($probe.answer | str substring 0..60)" }
    if not $healthy { return $"chat SLOW: ($took) — degraded runner or queue \(15/11: qwen starvation\)" }
    $"($models) models, chat ($took)"
}

# The index-run verdict, with the clock injected by the caller: the signal is
# the last SUCCESSFUL run, not document mtimes — a quiet corpus is not stale.
export def index-verdict [date: DateText, now: Clock]: nothing -> CheckVerdict {
    if ($date | is-empty) {
        return {ok: false, detail: "no index run recorded", hint: "run agent-brain index (corpus.txt)"}
    }
    let age: Age = ($now - ($date | into datetime))
    {ok: ($age < 7day), detail: $"last index run ($date)", hint: "run agent-brain index (corpus.txt)"}
}

# The learning loop's liveness: the memory worker must exist and beat inside
# 120 s. /health answering while memory is frozen was the 15/12 blind spot.
export def worker-verdict [workers: WorkerRows]: nothing -> CheckVerdict {
    let memory: MaybeWorker = ($workers | where name == 'memory-worker' | get -o 0)
    if $memory == null {
        # Absence is a shape, not a signal: a brain from before liveness, or a
        # deliberately disabled worker. A REPORTED worker that stopped beating
        # is the failure this check exists for.
        return {ok: true, detail: "no worker liveness reported (pre-liveness brain)", hint: ""}
    }
    if $memory.heartbeatAgeMs > 120_000 {
        return {ok: false, detail: $"memory worker stale ($memory.heartbeatAgeMs) ms — learning stopped", hint: "launchctl kickstart -k gui/501/com.zcode.agent-brain"}
    }
    {ok: true, detail: $"memory worker beat ($memory.heartbeatAgeMs) ms", hint: ""}
}

# The learning loop's own health: a CLOSED embed breaker and a backlog under
# the limit. Measured 15/12: the worker died while every layer stayed green;
# a wedged HalfOpen breaker also rejects every read embed until a restart.
export def memory-pipeline-verdict [
    pending: PendingTurns,
    breaker: BreakerState,
    limit: PendingTurns = 50,
]: nothing -> CheckVerdict {
    if $breaker == "Open" {
        return {ok: false, detail: $"embed breaker OPEN — backlog ($pending) turns", hint: "provider failing: check /health workers and the embed latency"}
    }
    if $pending > $limit {
        return {ok: false, detail: $"backlog ($pending) turns — worker stuck or provider slow", hint: "check /health workers and the provider latency"}
    }
    {ok: true, detail: $"backlog ($pending) turns, breaker ($breaker)", hint: ""}
}

# The useful line of a failed CLI's stderr: the CLI's own `fail` line
# ("agent-brain: ...") wins even after retry WARN lines; without it a stack
# trace's FIRST non-empty line names the cause (its LAST line is only a
# frame — "at ...MainKt.main(Main.kt:190)").
export def failure-line [stderr: StderrText]: nothing -> DetailText {
    let lines: StderrLines = ($stderr | lines | where {|l| ($l | str trim) != ""})
    let cli: StderrLines = ($lines | where {|l| ($l | str trim) | str starts-with "agent-brain:"})
    if not ($cli | is-empty) { return ($cli | last) }
    if ($lines | is-empty) { return "failed with no stderr" }
    $lines | first
}

# each check answers the uniform {ok, detail, hint} payload; the check
# names/details/hints are the owner-facing report voice
# exported so brain-sentinel.nu can reuse the whole engine
export def checks []: nothing -> LayerChecks {
    [
        # 1. launchd: the boot chain loaded
        {
            layer: "launchd"
            check: "boot chain loaded"
            f: {||
                let l: ShellRun = (launchctl list | complete)
                if $l.exit_code != 0 {
                    return {ok: false, detail: "launchctl failed", hint: "check the GUI session"}
                }
                let rows: AgentRows = ($l.stdout | lines | where {|row| $row =~ 'com\.zcode' } | parse "{pid}\t{exit}\t{label}")
                let need: NeedLabels = ["com.zcode.colima", "com.zcode.stack-up", "com.zcode.agent-brain", "com.zcode.brain-mcp"]
                let missing: MissingLabels = (missing-labels $rows $need)
                {ok: ($missing | is-empty), detail: (if ($missing | is-empty) { "4/4 agents" } else { $"missing: ($missing | str join ', ')" }), hint: "bootstrap with launchctl bootstrap gui/501 <plist>"}
            }
        }
        # 2. colima
        {
            layer: "vm"
            check: "colima running"
            f: {||
                let s: ShellRun = (run-external /opt/homebrew/bin/colima status | complete)
                {ok: ($s.exit_code == 0), detail: (if $s.exit_code == 0 { "up" } else { "down" }), hint: "the watchdog brings it up in ≤2min (log ~/Library/Logs/colima-watchdog.log)"}
            }
        }
        # 3. containers
        {
            layer: "containers"
            check: "pg/redpanda/prometheus/grafana healthy"
            f: {||
                let ps: ShellRun = (docker ps --format "{{.Names}}\t{{.Status}}" | complete)
                if $ps.exit_code != 0 {
                    return {ok: false, detail: "docker not answering", hint: "colima is down"}
                }
                let bad: ContainerRows = (unhealthy-containers ($ps.stdout | lines | parse "{name}\t{status}"))
                {ok: ($bad | is-empty), detail: (if ($bad | is-empty) { "4/4 healthy" } else { $"bad: ($bad | get name | str join ', ')" }), hint: "docker compose -f ~/Projects/agent-brain/docker-compose.yml up -d --wait"}
            }
        }
        # 4. brain serve HTTP
        {
            layer: "brain"
            check: "serve /health ok (8765)"
            f: {||
                let h: HttpHealth = (http get -m 5sec http://127.0.0.1:8765/health)
                let workers: WorkerRows = (try { $h | get workers } catch { [] })
                let w: CheckVerdict = (worker-verdict $workers)
                {ok: ($h.status == "ok" and $w.ok), detail: $"status ($h.status) · ($w.detail)", hint: (if $w.ok { "launchctl kickstart -k gui/501/com.zcode.agent-brain (log ~/Library/Logs/agent-brain.log)" } else { $w.hint })}
            }
        }
        # 5. ollama (embeddings + a CHAT probe — the 15/11 blind spot: the tags
        # endpoint stayed green for 4 h while every chat call starved behind a
        # degraded runner; a tiny say-ok with a latency budget speaks the truth)
        {
            layer: "ollama"
            check: "embeddings + chat alive"
            f: {||
                let t: TagsAnswer = (http get -m 5sec http://127.0.0.1:11434/api/tags)
                let chat_body: ChatBody = ({model: "qwen2.5:1.5b", stream: false, messages: [{role: "user", content: "say ok"}], options: {temperature: 0, num_predict: 8}} | to json -r)
                let t0: StartedAt = (date now)
                let probe: ChatProbe = (try {
                    {answer: (http post -m 15sec --content-type application/json http://127.0.0.1:11434/api/chat $chat_body | get message.content), ok: true}
                } catch {|err|
                    {answer: $err.msg, ok: false}
                })
                let took: Took = ((date now) - $t0)
                # 15 s for an 8-token answer on a loaded box is already generous:
                # healthy = sub-second, the 15/11 degradation measured 25-60 s.
                let chat_ok: ChatOkFlag = (chat-ok $probe $took)
                let detail: DetailText = (chat-detail $probe $took ($t.models | length))
                {ok: $chat_ok, detail: $detail, hint: "brew services restart ollama; if it persists: RAM pressure (idle daemons) — see ~/Library/Logs/agent-brain.log"}
            }
        }
        # 6. RAG end-to-end (pg + embeddings)
        {
            layer: "rag"
            check: "hybrid query with citations"
            f: {||
                let q: ShellRun = (cli ["query", "nushell job recv timeout", "--k", "1"])
                {ok: ($q.exit_code == 0), detail: (if $q.exit_code == 0 { "ok" } else { failure-line $q.stderr }), hint: "run agent-brain index (corpus.txt)"}
            }
        }
        # 7. durable memory
        {
            layer: "memory"
            check: "hybrid memory search"
            f: {||
                let m: ShellRun = (cli ["memory", "search", "kap functional design", "--k", "1"])
                {ok: ($m.exit_code == 0), detail: (if $m.exit_code == 0 { "ok" } else { failure-line $m.stderr }), hint: "check pg and ollama"}
            }
        }
        # 7b. the learning loop itself: worker backlog and the embed breaker
        {
            layer: "memory"
            check: "worker backlog + embed breaker"
            f: {||
                let s = (try { http get -m 5sec http://127.0.0.1:8765/memory/status } catch { null })
                if $s == null {
                    return {ok: false, detail: "/memory/status unreachable", hint: "brain serve"}
                }
                memory-pipeline-verdict ($s.pendingTurns | into int) ($s.breaker | into string)
            }
        }
        # 8. index run freshness — the corpus must not rot silently (born from the
        # human-num episode: a stale index reads like a bug everywhere else).
        # The signal is the last RUN (index_runs), not document mtimes: a quiet
        # corpus is not a stale index (fixed 10/12 after a reindex added 0 docs).
        {
            layer: "index"
            check: "index run freshness (max index_runs.ran_at < 7 days)"
            f: {||
                let db: DbName = (brain-db)
                let q: ShellRun = ("SELECT to_char(max(ran_at), 'YYYY-MM-DD') FROM index_runs;"
                    | docker exec -i agent-brain-pg psql -U brain -d $db -t | complete)
                if $q.exit_code != 0 {
                    return {ok: false, detail: "psql did not answer", hint: "containers/pg layer"}
                }
                let d: DateText = ($q.stdout | lines | where {|l| ($l | str trim) != ""} | first | str trim)
                index-verdict $d (date now)
            }
        }
    ]
}

def main []: nothing -> nothing {
    let results: ResultRows = (checks | each {|c|
        let r: CheckVerdict = (try { do $c.f } catch {|err| {ok: false, detail: $"exception: ($err.msg)", hint: "review the script"}})
        {layer: $c.layer, check: $c.check, status: (if $r.ok { "✓" } else { "✗" }), detail: $r.detail, hint: $r.hint}
    })
    print ($results | select layer check status detail | table --index false)
    let bad: ResultRows = ($results | where status == "✗")
    if ($bad | is-empty) {
        print "SYSTEM HEALTHY ✓ — every layer answers"
    } else {
        print $"--- ($bad | length) layers down; hints:"
        $bad | each {|b| print $"· ($b.layer): ($b.hint)" }
        exit 1
    }
}
