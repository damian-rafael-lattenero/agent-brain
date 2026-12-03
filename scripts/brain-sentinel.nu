#!/Users/lattenero/.local/bin/nu-nightly
# brain-sentinel.nu — the 24/7 external watcher of the brain's architecture.
#
# Patterns (researched 2026-11-14, see memory):
#   - LAYERED BLACK-BOX checks: reuses health-check.nu's engine verbatim
#     (launchd chain, colima, containers, serve /health, ollama, RAG e2e,
#     memory search, index freshness). Nobody trusts the system's own word
#     alone — layer 6 queries the RAG like a real user.
#   - TRANSITION-ONLY alerts (alert-fatigue law): a Telegram message fires
#     on down->up and up->down changes only, never per-pass. Every alert
#     carries its runbook hint.
#   - DEAD MAN'S SWITCH (heartbeat inversion): every ALL-GREEN pass pings
#     the healthchecks.io check; the SILENCE alerts. This is the only layer
#     that lives outside the Mac — it catches the death of the sentinel
#     itself, launchd, or the whole machine.
#   - SEPARATE FAILURE DOMAIN: launchd-owned (survives ZCode restarts),
#     zero dependency on the brain to ALERT (Telegram direct, token via
#     curl config on stdin — the bot-healer pattern, token never in argv).
#
# Wiring: com.zcode.brain-sentinel LaunchAgent, StartInterval 120.
# State: ~/.zcode/agent-brain/sentinel-state.json
# Heartbeat URL: ~/.zcode/agent-brain/sentinel-heartbeat.url (0600; missing
#   file = honest degrade, the sentinel logs it once per pass, no alerts)
# Secrets: token/chat come from ~/.zcode/telegram-remote.json (never here).

use health-check.nu checks

# launchd agents run with a minimal PATH (/usr/bin:/bin:...) — docker, colima
# and friends live in the homebrew/local bins. Fix it once, up front, so every
# layer resolves its externals (the colima-watchdog idiom, one level up).
$env.PATH = ($env.PATH | append [/opt/homebrew/bin /usr/local/bin])

const STATE: string = "/Users/lattenero/.zcode/agent-brain/sentinel-state.json"
const HEARTBEAT: string = "/Users/lattenero/.zcode/agent-brain/sentinel-heartbeat.url"

# The type aliases (the owner's 22/11 law): the shapes read once, the
# signatures spell the name. Rule rows compose: a named row type + a named
# book type (measured 22/11 — the owner's subtype-alias ask).
type LayerVerdict = record<layer: string, check: string, ok: bool, detail: string, hint: string>
type DownState = record<down: list<string>>
type DetailRule = record<when: closure, render: closure>
type DetailRules = list<DetailRule>

# Stateless sendMessage — the bot-healer pattern: token rides curl's config
# on stdin, never argv; it never touches getUpdates so it cannot fight the
# daemon's polling monopoly.
def tg-send [text: string]: nothing -> nothing {
    let cfg: any = (try { open --raw ~/.zcode/telegram-remote.json | from json } catch { null })
    if $cfg == null { return }
    let token: string = ($cfg | get --optional token | default "")
    # chat_id lands as an int in telegram-remote.json: coerce ONCE at this boundary
    # (the runtime annotation check refuses an int assigned to a string).
    let chat: string = ($cfg | get --optional chat_id | default "" | into string)
    if ($token | is-empty) or ($chat | is-empty) { return }
    let payload: string = ({chat_id: ($chat | into string), text: $text} | to json)
    let curlCfg: string = $"url = \"https://api.telegram.org/bot($token)/sendMessage\"\n"
    $curlCfg | curl -sS --config - --header "Content-Type: application/json" --data $payload --max-time 8 -o /dev/null
}

# One pass over every layer; returns the rows with their verdicts.
# Layer detail is UNTRUSTED shape (a check may answer a list of strings) —
# it is normalized ONCE at this boundary into the string the annotation
# promises (parse-don't-validate). Before this, a list-detail tripped the
# runtime annotation check and killed the run (measured 15/11 morning).
# The detail-shape classifier as a predicate table (the mode-table law —
# the branch chain DIES, not relocates): predicate → render closure in the
# same row, precedence in row order, catch-all last.
def normalize-detail [d: any]: nothing -> string {
    let shapes: DetailRules = [
        {when: {|x: any| ($x | describe) == "string"}, render: {|x: any| $x}}
        {when: {|x: any| ($x | describe) == "list<string>"}, render: {|x: any| $x | str join "; "}}
        {when: {|x: any| true}, render: {|x: any| $x | into string}}
    ]
    let hit: record = ($shapes | where {|s| do $s.when $d } | first)
    do $hit.render $d
}

def run-layers []: nothing -> list<LayerVerdict> {
    checks | each {|c|
        let r: any = (try { do $c.f } catch {|err| {ok: false, detail: $"exception: ($err.msg)", hint: "review the script"}})
        {layer: $c.layer, check: $c.check, ok: ($r.ok | default false), detail: (normalize-detail ($r.detail | default "?")), hint: (normalize-detail ($r.hint | default ""))}
    }
}

def load-state []: nothing -> DownState {
    let s: any = (try { open --raw $STATE | from json } catch { null })
    if $s == null { {down: []} } else { {down: ($s.down? | default [])} }
}

def main [--dry-run(-d), --status(-s)]: nothing -> nothing {
    if $status {
        print (load-state | to json)
        return
    }
    let rows: list<LayerVerdict> = (run-layers)
    let bad: list<LayerVerdict> = ($rows | where {|r| not $r.ok})
    let prev: DownState = (load-state)
    let nowDown: list<string> = ($bad | get layer)
    let newDowns: list<LayerVerdict> = ($bad | where {|r| $r.layer not-in $prev.down})
    let newUps: list<string> = ($prev.down | where {|l| $l not-in $nowDown})

    let stamp: string = (date now | format date "%Y-%m-%d %H:%M:%S")
    if not ($dry_run) {
        # transitions only — one message per state change, hint included
        $newDowns | each {|r|
            tg-send $"🧠⚠️ brain-sentinel — layer DOWN: ($r.layer) (($r.check))\n($r.detail)\n🔧 ($r.hint)"
        }
        $newUps | each {|l|
            tg-send $"🧠✅ brain-sentinel — layer RECOVERED: ($l)"
        }
        # the dead man's switch: ping ONLY on a fully green pass. A failed ping
        # must NEVER kill the pass before the state save (audit 17/11: lost
        # transitions -> re-alerts) — log honestly and continue.
        if ($bad | is-empty) {
            let hb: string = (try { open --raw $HEARTBEAT | str trim } catch { "" })
            if not ($hb | is-empty) {
                try { http get -m 5sec $hb | ignore } catch {|err|
                    print $"($stamp) heartbeat ping failed: ($err.msg)"
                }
            }
        }
        {down: $nowDown} | to json | save --force $STATE
    }
    let verdict: string = (if ($bad | is-empty) { "ALL GREEN" } else { $"($bad | length) down: ($nowDown | str join ', ')" })
    print $"($stamp) ($verdict)(if $dry_run { ' [dry-run]' } else { '' })"
    if ($bad | is-empty) { exit 0 } else { exit 1 }
}
