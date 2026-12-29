#!/Users/lattenero/.local/bin/nu-nightly
# One-minute progress line for the context reindex, sent on the firehose
# bot's throat. The launchd job runs every 60 s; on the result file it sends
# the final numbers once and unloads itself. Read-only against Postgres.
const DB: string = "agent_brain_go_qwen"
const DOCKER: string = "/opt/homebrew/bin/docker"
const RESULT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/context-reindex-result.json"
const EVAL: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/production-eval3.json"
const STATE: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/context-progress-finished.json"
const REMOTE: path = "/Users/lattenero/.zcode/telegram-remote.json"
const LABEL: string = "com.zcode.brain-context-progress"

def fingerprint []: nothing -> list<int> {
    let line: string = (^$DOCKER exec agent-brain-pg psql -U brain -d $DB -t -A -F ',' -c "SELECT count(*) FILTER (WHERE context_text IS NOT NULL), count(*) FILTER (WHERE context_origin = 'fallback'), count(*) FROM documents;" | str trim)
    $line | split row ',' | each {|cell| $cell | into int }
}

def send-fire [text: string, loud: bool]: nothing -> nothing {
    let cfg: record = (open --raw $REMOTE | from json)
    let token: string = ($cfg.firehose_token? | default "" | into string)
    let chat: any = ($cfg.chat_id? | default "")
    if ($token | is-empty) or ($chat | is-empty) { return }
    let body: string = ({chat_id: $chat, text: $text, disable_notification: (not $loud)} | to json)
    http post -m 10sec -t application/json $"https://api.telegram.org/bot($token)/sendMessage" $body | ignore
}

def score-text []: nothing -> string {
    let rows: list<record<when: bool, text: closure>> = [
        {when: ($EVAL | path exists), text: {||
            let report: record = (open --raw $EVAL | from json)
            let s: record = ($report.summary? | default {})
            let parts: list<string> = [
                ("target " + (($s.medianTarget? | default '?') | into string) + "/41")
                ("answer " + (($s.medianAnswer5? | default '?') | into string) + "/41")
                ("evidence " + (($s.medianEvidence5? | default '?') | into string) + "/41")
                ("candidate exact " + (($s.medianCandidateExact50? | default '?') | into string) + "/41")
                ("candidate evidence " + (($s.medianCandidateEvidence50? | default '?') | into string) + "/41")
                ("p95 " + (($s.maximumP95Ms? | default '?') | into string) + "ms")
            ]
            $parts | str join ' · '
        }}
        {when: true, text: {|| "the eval report is missing"}}
    ]
    do (($rows | where {|row| $row.when } | first).text)
}

def finish-fire []: nothing -> nothing {
    let score: string = (score-text)
    send-fire $"🏁 RAG context A/B done — ($score)" true
    {finishedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), score: $score} | to json | save --force $STATE
    ^launchctl bootout gui/(^id -u | str trim) $LABEL
}

def main []: nothing -> nothing {
    if ($STATE | path exists) { return }
    let counts: list<int> = (fingerprint)
    let done: int = ($counts | get 0)
    let fallback: int = ($counts | get 1)
    let total: int = ($counts | get 2)
    let pct: int = ((($done * 100) / $total) | math round)
    let progress: string = (($done | into string) + "/" + ($total | into string))
    let pctText: string = (($pct | into string) + "%")
    let modes: list<record<when: bool, run: closure>> = [
        {when: ($RESULT | path exists), run: {|| finish-fire }}
        {when: ($done >= $total), run: {|| send-fire $"🧠 RAG context: indexing complete ($progress) · the three-run A/B is running" false }}
        {when: true, run: {|| send-fire $"🧠 RAG context: ($progress) docs ($pctText) · ($fallback) fallbacks · indexing" false }}
    ]
    do (($modes | where {|row| $row.when } | first).run)
}
