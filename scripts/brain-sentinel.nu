#!/Users/lattenero/.local/bin/nu-nightly
# brain-sentinel.nu — the 24/7 external watcher of the brain's architecture.
#
# Patterns (researched 2026-11-14, see memory):
#   - LAYERED BLACK-BOX checks: reuses health-check.nu's engine verbatim
#     (launchd chain, colima, containers, serve /health, ollama, RAG e2e,
#     memory search, index freshness). Nobody trusts the system's own word
#     alone — layer 6 queries the RAG like a real user.
#   - TRANSITION-ONLY alerts (alert-fatigue law): a Telegram message fires
#     on down->up and up->down changes only, never per-pass. A DOWN is
#     announced only after TWO consecutive failed passes — one failed
#     measurement is noise (a remote 429, a restart mid-pass), never a state;
#     a single-pass flap produces no message at all. Every alert carries its
#     runbook hint.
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
#
# aliases: strict

use health-check.nu checks
use /Users/lattenero/Scripts/lib/log.nu [log-step]

# launchd agents run with a minimal PATH (/usr/bin:/bin:...) — docker, colima
# and friends live in the homebrew/local bins. Fix it once, up front, so every
# layer resolves its externals (the colima-watchdog idiom, one level up).
$env.PATH = ($env.PATH | append [/opt/homebrew/bin /usr/local/bin])

export type StatePath = string
export type HeartbeatPath = string
export type Message = string
export type Token = string
export type ChatId = string
export type Payload = string
export type CurlConfig = string
export type DetailText = string
export type Stamp = string
export type HeartbeatUrl = string
export type VerdictText = string
export type LayerName = string
export type LayerNames = list<LayerName>
export type LayerVerdict = record<layer: string, check: string, ok: bool, detail: string, hint: string>
export type LayerVerdicts = list<LayerVerdict>
export type DownState = record<down: LayerNames, seen: LayerNames>
export type Transition = record<bad: LayerVerdicts, nowDown: LayerNames, downs: LayerVerdicts, ups: LayerNames, seen: LayerNames>
export type DetailRule = record<when: closure, render: closure>
export type DetailRules = list<DetailRule>

# boundary: sentinel-state.json is our own persisted JSON; only down[] is read.
export type StateAnswer = any

# boundary: telegram-remote.json is a local secret file; only token and chat_id are read.
export type RemoteConfig = any

# boundary: a check's payload may answer any shape; ok/detail/hint are read with defaults and normalized once.
export type LayerAnswer = any

# boundary: a check's detail is untrusted (string, list or other); normalize-detail collapses it exactly once.
export type RawDetail = any

const STATE: StatePath = "/Users/lattenero/.zcode/agent-brain/sentinel-state.json"
const HEARTBEAT: HeartbeatPath = "/Users/lattenero/.zcode/agent-brain/sentinel-heartbeat.url"

# Stateless sendMessage — the bot-healer pattern: token rides curl's config
# on stdin, never argv; it never touches getUpdates so it cannot fight the
# daemon's polling monopoly.
def tg-send [text: Message]: nothing -> nothing {
    let cfg: RemoteConfig = (try { open --raw ~/.zcode/telegram-remote.json | from json } catch { null })
    if $cfg == null { return }
    let token: Token = ($cfg | get --optional token | default "")
    # chat_id lands as an int in telegram-remote.json: coerce ONCE at this boundary
    # (the runtime annotation check refuses an int assigned to a string).
    let chat: ChatId = ($cfg | get --optional chat_id | default "" | into string)
    if ($token | is-empty) or ($chat | is-empty) { return }
    let payload: Payload = ({chat_id: ($chat | into string), text: $text} | to json)
    let curlCfg: CurlConfig = $"url = \"https://api.telegram.org/bot($token)/sendMessage\"\n"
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
export def normalize-detail [d: RawDetail]: nothing -> DetailText {
    let shapes: DetailRules = [
        {when: {|x: RawDetail| ($x | describe) == "string"}, render: {|x: RawDetail| $x}}
        {when: {|x: RawDetail| ($x | describe) == "list<string>"}, render: {|x: RawDetail| $x | str join "; "}}
        {when: {|x: RawDetail| true}, render: {|x: RawDetail| $x | into string}}
    ]
    let hit: DetailRule = ($shapes | where {|s| do $s.when $d } | first)
    do $hit.render $d
}

# The alert-fatigue law as data: the rows failing NOW, the layers already
# announced DOWN, and the CHANGES against the previous pass. A layer is a
# silent CANDIDATE on its first failed pass and becomes DOWN only after two
# consecutive failures; recovery speaks immediately. A single-pass flap
# therefore produces no message at all — one measurement is not a state.
export def transitions [prevDown: LayerNames, prevSeen: LayerNames, rows: LayerVerdicts]: nothing -> Transition {
    let bad: LayerVerdicts = ($rows | where {|r| not $r.ok})
    let failing: LayerNames = ($bad | get layer)
    let confirmed: LayerNames = ($failing | where {|l| $l in $prevSeen})
    let newlyDown: LayerNames = ($confirmed | where {|l| $l not-in $prevDown})
    let ups: LayerNames = ($prevDown | where {|l| $l not-in $failing})
    let nowDown: LayerNames = (($prevDown | where {|l| $l in $failing}) | append $newlyDown | uniq)
    {
        bad: $bad
        nowDown: $nowDown
        downs: ($bad | where {|r| $r.layer in $newlyDown})
        ups: $ups
        seen: ($failing | where {|l| $l not-in $nowDown})
    }
}

def run-layers []: nothing -> LayerVerdicts {
    checks | each {|c|
        let r: LayerAnswer = (try { do $c.f } catch {|err| {ok: false, detail: $"exception: ($err.msg)", hint: "review the script"}})
        {layer: $c.layer, check: $c.check, ok: ($r.ok | default false), detail: (normalize-detail ($r.detail | default "?")), hint: (normalize-detail ($r.hint | default ""))}
    }
}

def load-state []: nothing -> DownState {
    let s: StateAnswer = (try { open --raw $STATE | from json } catch { null })
    if $s == null { {down: [], seen: []} } else { {down: ($s.down? | default []), seen: ($s.seen? | default [])} }
}

# Transitions only — one message per state change, hint included.
def send-transitions [newDowns: LayerVerdicts, newUps: LayerNames]: nothing -> nothing {
    $newDowns | each {|r|
        tg-send $"🧠⚠️ brain-sentinel — layer DOWN: ($r.layer) (($r.check))\n($r.detail)\n🔧 ($r.hint)"
    } | ignore
    $newUps | each {|l|
        tg-send $"🧠✅ brain-sentinel — layer RECOVERED: ($l)"
    } | ignore
}

def save-state [down: LayerNames, seen: LayerNames]: nothing -> nothing {
    log-step $"state saved: down=($down | to json) seen=($seen | to json)"
    {down: $down, seen: $seen} | to json | save --force $STATE
}

# The dead man's switch: ping ONLY on a fully green pass. A failed ping must
# NEVER kill the pass after the state save (audit 17/11: lost transitions ->
# re-alerts) — log honestly and continue.
def heartbeat-if-green [bad: LayerVerdicts, stamp: Stamp]: nothing -> nothing {
    if not ($bad | is-empty) { return }
    let hb: HeartbeatUrl = (try { open --raw $HEARTBEAT | str trim } catch { "" })
    if ($hb | is-empty) { return }
    try { http get -m 5sec $hb | ignore } catch {|err| print $"($stamp) heartbeat ping failed: ($err.msg)" }
}

def main [--dry-run(-d), --status(-s)]: nothing -> nothing {
    if $status {
        print (load-state | to json)
        return
    }
    let rows: LayerVerdicts = (run-layers)
    let prev: DownState = (load-state)
    let moved: Transition = (transitions $prev.down $prev.seen $rows)

    let stamp: Stamp = (date now | format date "%Y-%m-%d %H:%M:%S")
    if not ($dry_run) {
        send-transitions $moved.downs $moved.ups
        save-state $moved.nowDown $moved.seen
        heartbeat-if-green $moved.bad $stamp
    }
    # The verdict as the mode table (predicate -> render, precedence in row order).
    let verdict_rules: DetailRules = [
        {when: {|m: Transition| ($m.bad | is-empty)}, render: {|m: Transition| "ALL GREEN"}}
        {when: {|m: Transition| ($m.nowDown | is-empty)}, render: {|m: Transition| $"watching: ($m.seen | str join ', ')"}}
        {when: {|m: Transition| true}, render: {|m: Transition| $"($m.nowDown | length) down: ($m.nowDown | str join ', ')"}}
    ]
    let hit: DetailRule = ($verdict_rules | where {|s| do $s.when $moved } | first)
    let verdict: VerdictText = (do $hit.render $moved)
    print $"($stamp) ($verdict)(if $dry_run { ' [dry-run]' } else { '' })"
    if ($moved.bad | is-empty) { exit 0 } else { exit 1 }
}
