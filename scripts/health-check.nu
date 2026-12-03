#!/Users/lattenero/.local/bin/nu-nightly
# health-check.nu — the whole stack's verdict in one screen.
# Layers: launchd (boot chain) → colima → containers → brain serve → ollama →
# RAG → memory. Check names, details and hints are the owner-facing report and
# the Telegram alert text, so they are English like the rest of the fleet.
# Usage: nu ~/Projects/agent-brain/scripts/health-check.nu
# Doctrine: complete for externals, try/catch for recoverables, zero sleeps.

const BIN: string = "/Users/lattenero/Projects/agent-brain/core/build/install/agent-brain/bin/agent-brain"
const KEY_FILE: string = "/Users/lattenero/.zcode/agent-brain/judge-api-key"

# The CLI checks need the embedding key: a launchd context carries no env, so
# read the durable file per call (serve-brain.nu's relay, same secret).
def cli [args: list<string>]: nothing -> record {
    let key: string = (if ($KEY_FILE | path exists) { open --raw $KEY_FILE | str trim } else { "" })
    with-env {OPENCODE_API_KEY: $key, GLM_API_KEY: $key} { run-external $BIN ...$args | complete }
}

# The type aliases (the owner's 22/11 law): the shapes read once, the
# signatures spell the name. Each check row carries its closure; each
# closure answers the uniform payload. Rule rows compose: a named row type
# + a named book type (measured 22/11 — the owner's subtype-alias ask).
type LayerCheck = record<layer: string, check: string, f: closure>
type DetailRule = record<when: closure, render: closure>
type DetailRules = list<DetailRule>

# each check answers the uniform {layer, check, ok, detail, hint} payload;
# the check names/details/hints are the owner-facing report voice
# exported so brain-sentinel.nu can reuse the whole engine
export def checks []: nothing -> list<LayerCheck> {
    [
        # 1. launchd: the boot chain loaded
        {
            layer: "launchd"
            check: "boot chain loaded"
            f: {||
                let l: record = (launchctl list | complete)
                if $l.exit_code != 0 {
                    {ok: false, detail: "launchctl failed", hint: "check the GUI session"}
                } else {
                    let rows: table = ($l.stdout | lines | where {|row| $row =~ 'com\.zcode' } | parse "{pid}\t{exit}\t{label}")
                    let need: list<string> = ["com.zcode.colima", "com.zcode.stack-up", "com.zcode.agent-brain", "com.zcode.brain-mcp"]
                    let missing: list<string> = ($need | where {|n| ($rows | where label == $n | length) == 0 })
                    {ok: ($missing | is-empty), detail: (if ($missing | is-empty) { "4/4 agents" } else { $"missing: ($missing | str join ', ')" }), hint: "bootstrap with launchctl bootstrap gui/501 <plist>"}
                }
            }
        }
        # 2. colima
        {
            layer: "vm"
            check: "colima running"
            f: {||
                let s: record = (run-external /opt/homebrew/bin/colima status | complete)
                {ok: ($s.exit_code == 0), detail: (if $s.exit_code == 0 { "up" } else { "down" }), hint: "the watchdog brings it up in ≤2min (log ~/Library/Logs/colima-watchdog.log)"}
            }
        }
        # 3. containers
        {
            layer: "containers"
            check: "pg/redpanda/prometheus/grafana healthy"
            f: {||
                let ps: record = (docker ps --format "{{.Names}}\t{{.Status}}" | complete)
                if $ps.exit_code != 0 {
                    {ok: false, detail: "docker not answering", hint: "colima is down"}
                } else {
                    let bad: table = ($ps.stdout | lines | parse "{name}\t{status}" | where name =~ '^agent-brain' | where status !~ 'healthy')
                    {ok: ($bad | is-empty), detail: (if ($bad | is-empty) { "4/4 healthy" } else { $"bad: ($bad | get name | str join ', ')" }), hint: "docker compose -f ~/Projects/agent-brain/docker-compose.yml up -d --wait"}
                }
            }
        }
        # 4. brain serve HTTP
        {
            layer: "brain"
            check: "serve /health ok (8765)"
            f: {||
                let h: record = (http get -m 5sec http://127.0.0.1:8765/health)
                {ok: ($h.status == "ok"), detail: $"status ($h.status)", hint: "launchctl kickstart -k gui/501/com.zcode.agent-brain (log ~/Library/Logs/agent-brain.log)"}
            }
        }
        # 5. ollama (embeddings + a CHAT probe — the 15/11 blind spot: the tags
        # endpoint stayed green for 4 h while every chat call starved behind a
        # degraded runner; a tiny say-ok with a latency budget speaks the truth)
        {
            layer: "ollama"
            check: "embeddings + chat alive"
            f: {||
                let t: record = (http get -m 5sec http://127.0.0.1:11434/api/tags)
                let chat_body: string = ({model: "qwen2.5:1.5b", stream: false, messages: [{role: "user", content: "say ok"}], options: {temperature: 0, num_predict: 8}} | to json -r)
                let t0: datetime = (date now)
                let probe: record = (try {
                    {answer: (http post -m 15sec --content-type application/json http://127.0.0.1:11434/api/chat $chat_body | get message.content), ok: true}
                } catch {|err|
                    {answer: $err.msg, ok: false}
                })
                let took: duration = ((date now) - $t0)
                # 15 s for an 8-token answer on a loaded box is already generous:
                # healthy = sub-second, the 15/11 degradation measured 25-60 s.
                let chat_ok: bool = ($probe.ok and ($took < 15sec))
                # the detail classifier as a predicate table — precedence in
                # row order, catch-all last (the mode-table law).
                let detailRows: DetailRules = [
                    {when: {|p: record| not $p.ok}, render: {|p: record| $"chat DOWN: ($p.answer | str substring 0..60)"}}
                    {when: {|p: record| not $chat_ok}, render: {|p: record| $"chat SLOW: ($took) — degraded runner or queue (15/11: qwen starvation)"}}
                    {when: {|p: record| true}, render: {|p: record| $"($t.models | length) models, chat ($took)"}}
                ]
                let hit: record = ($detailRows | where {|r| do $r.when $probe } | first)
                let detail: string = (do $hit.render $probe)
                {ok: $chat_ok, detail: $detail, hint: "brew services restart ollama; if it persists: RAM pressure (idle daemons) — see ~/Library/Logs/agent-brain.log"}
            }
        }
        # 6. RAG end-to-end (pg + embeddings)
        {
            layer: "rag"
            check: "hybrid query with citations"
            f: {||
                let q: record = (cli ["query", "nushell job recv timeout", "--k", "1"])
                {ok: ($q.exit_code == 0), detail: (if $q.exit_code == 0 { "ok" } else { $q.stderr | lines | last }), hint: "run agent-brain index (corpus.txt)"}
            }
        }
        # 7. durable memory
        {
            layer: "memory"
            check: "hybrid memory search"
            f: {||
                let m: record = (cli ["memory", "search", "kap functional design", "--k", "1"])
                {ok: ($m.exit_code == 0), detail: (if $m.exit_code == 0 { "ok" } else { $m.stderr | lines | last }), hint: "check pg and ollama"}
            }
        }
        # 8. index freshness — the corpus must not rot silently (born from the
        # human-num episode: a stale index reads like a bug everywhere else)
        {
            layer: "index"
            check: "fresh documents (max updated_at < 7 days)"
            f: {||
                let q: record = ("SELECT to_char(max(updated_at), 'YYYY-MM-DD') FROM documents;"
                    | docker exec -i agent-brain-pg psql -U brain -d agent_brain -t | complete)
                if $q.exit_code != 0 {
                    {ok: false, detail: "psql did not answer", hint: "containers/pg layer"}
                } else {
                    let d: string = ($q.stdout | lines | where {|l| ($l | str trim) != ""} | first | str trim)
                    if ($d | is-empty) {
                        {ok: false, detail: "no documents", hint: "run agent-brain index (corpus.txt)"}
                    } else {
                        let age: duration = ((date now) - ($d | into datetime))
                        {ok: ($age < 7day), detail: $"last update ($d)", hint: "run agent-brain index (corpus.txt)"}
                    }
                }
            }
        }
    ]
}

def main []: nothing -> nothing {
    let results: table = (checks | each {|c|
        let r: record = (try { do $c.f } catch {|err| {ok: false, detail: $"exception: ($err.msg)", hint: "review the script"}})
        {layer: $c.layer, check: $c.check, status: (if $r.ok { "✓" } else { "✗" }), detail: $r.detail, hint: $r.hint}
    })
    print ($results | select layer check status detail | table --index false)
    let bad: table = ($results | where status == "✗")
    if ($bad | is-empty) {
        print "SYSTEM HEALTHY ✓ — every layer answers"
    } else {
        print $"--- ($bad | length) layer(s) down; hints:"
        $bad | each {|b| print $"· ($b.layer): ($b.hint)" }
        exit 1
    }
}
