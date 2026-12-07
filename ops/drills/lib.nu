# ops/drills/lib.nu — the typed helpers every T7 drill shares.
#
# House rules encoded here: no bash, no mutable poll loop. A readiness signal
# that cannot push (Prometheus counters, /ready, /bus/status) takes the RETRY
# arm of the event-or-retry law — the one home is Scripts/lib/retry.nu.
#
# aliases: strict

use /Users/lattenero/Scripts/lib/retry.nu [retry-probe]

export type Text = string
export type SeriesText = string
export type UrlText = string
export type Flag = bool
export type Pid = int
export type Status = int
export type Value = float
export type Label = string
export type Domain = string
export type PanelTitle = string
export type Promql = string
export type ShellRun = record<exit_code: int, stdout: string, stderr: string>

# boundary: a JSON endpoint's body is untrusted; the drill reads the fields it asserts.
export type JsonBody = any

export type HttpJson = record<status: int, body: JsonBody>

# The selector's verdict: whether the cut target is exactly one of label/pid.
export type SelectorCheck = record<ok: bool, message: Text>

# The exactly-one law every drill shares: one cut target, a launchd label OR a
# bare pid, never both and never neither. The message is the one the run stops with.
export def selector-check [label: Label, pid: Pid]: nothing -> SelectorCheck {
    let has_label: Flag = (not ($label | is-empty))
    let has_pid: Flag = ($pid > 0)
    if $has_label == $has_pid {
        {ok: false, message: "give exactly one of --label (launchd job) or --pid (bare process)"}
    } else {
        {ok: true, message: ""}
    }
}

# One metric line's value, by the exact series as rendered (name + labels).
export def metric-value [body: Text, series: SeriesText]: nothing -> Value {
    let hit = ($body | lines | where {|line| $line | str starts-with $"($series) " })
    if ($hit | is-empty) {
        error make { msg: $"metric absent: ($series) — the surface never ran, or the name changed" }
    }
    $hit | last | split row ' ' | last | into float
}

# Whether a series is in the exposition at all: absence is a fact, not an error.
export def metric-present [body: Text, series: SeriesText]: nothing -> Flag {
    ($body | lines | where {|line| $line | str starts-with $"($series) " } | is-not-empty)
}

# The exposition body. A non-200 is an error that says which endpoint and
# which build the drill expects.
export def scrape [url: UrlText]: nothing -> Text {
    let response = (http get -r -m 3sec --full --allow-errors $url)
    if $response.status != 200 {
        error make {
            msg: $"scrape ($url) answered ($response.status) — this drill asserts the exposition; deploy the U5d build first"
        }
    }
    $response.body
}

# A JSON endpoint's status and parsed body, whatever the status is (the
# caller decides what a non-200 means; /ready's 503 is an answer, not a fault).
export def http-json [url: UrlText]: nothing -> HttpJson {
    let response = (http get -r -m 3sec --full --allow-errors $url)
    { status: $response.status, body: ($response.body | from json) }
}

# An endpoint's HTTP status only.
export def http-status [url: UrlText]: nothing -> Status {
    let response = (http get -r -m 2sec --full --allow-errors $url)
    $response.status
}

# Whether a request succeeds at all: connection refused and timeout are false,
# which is exactly what "the process is down" looks like from here.
export def reachable [url: UrlText]: nothing -> Flag {
    try {
        http get -r -m 2sec --full $url | ignore
        true
    } catch {|_e|
        false
    }
}

# The drill's assertion: a false condition stops the run with its message.
export def require [condition: Flag, message: Text]: nothing -> nothing {
    if not $condition {
        error make { msg: $"ASSERT FAILED: ($message)" }
    }
}

# The drill's evidence line.
export def note [message: Text]: nothing -> nothing {
    print $"[drill] ($message)"
}

# The panel's exact PromQL, printed so the same fact can be read in Grafana.
export def panel [panel_title: PanelTitle, promql: Promql]: nothing -> nothing {
    print $"[panel] ($panel_title): ($promql)"
}

# Cuts a launchd job; KeepAlive is the supervisor that brings it back.
export def stop-label [label: Label, domain: Domain]: nothing -> nothing {
    let uid: Text = (^id -u | str trim)
    let target: Text = $"($domain)/($uid)/($label)"
    let result: ShellRun = (do { ^launchctl kill SIGKILL $target } | complete)
    if $result.exit_code != 0 {
        error make { msg: $"launchctl kill ($target) failed: ($result.stderr | str trim)" }
    }
    note $"cut: launchctl kill SIGKILL ($target)"
}

# Cuts a bare pid. Whatever supervises it (if anything) owns the recovery —
# the drill never starts processes behind the supervisor's back.
export def stop-pid [pid: Pid]: nothing -> nothing {
    kill --signal 9 $pid
    note $"cut: SIGKILL ($pid)"
}
