#!/Users/lattenero/.local/bin/nu-nightly
# One-minute progress line for the Doc2Query reindex, sent on the firehose
# bot's throat. The launchd job runs every 60 s; on the result file it sends
# the final count once and unloads itself. Read-only against Postgres.
const DB: string = "agent_brain_go_qwen"
const DOCKER: string = "/opt/homebrew/bin/docker"
const RESULT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/questions-reindex-result.json"
const STATE: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/questions-progress-finished.json"
const REMOTE: path = "/Users/lattenero/.zcode/telegram-remote.json"
const LABEL: string = "com.zcode.brain-questions-progress"

def fingerprint []: nothing -> list<int> {
    let line: string = (^$DOCKER exec agent-brain-pg psql -U brain -d $DB -t -A -F ',' -c "SELECT count(*) FILTER (WHERE questions_text IS NOT NULL), count(*) FROM documents;" | str trim)
    $line | split row ',' | each {|cell| $cell | into int }
}

export def send-fire [text: string, loud: bool]: nothing -> nothing {
    let cfg: record = (open --raw $REMOTE | from json)
    let token: string = ($cfg.firehose_token? | default "" | into string)
    let chat: any = ($cfg.chat_id? | default "")
    if ($token | is-empty) or ($chat | is-empty) { return }
    let body: string = ({chat_id: $chat, text: $text, disable_notification: (not $loud)} | to json)
    http post -m 10sec -t application/json $"https://api.telegram.org/bot($token)/sendMessage" $body | ignore
}

def finish-fire []: nothing -> nothing {
    let counts: list<int> = (fingerprint)
    let done: int = ($counts | get 0)
    let total: int = ($counts | get 1)
    let progress: string = (($done | into string) + "/" + ($total | into string))
    send-fire $"🏁 RAG Doc2Query reindex done — ($progress) documents with questions" true
    {finishedAt: (date now | format date "%Y-%m-%dT%H:%M:%S%z"), withQuestions: $done, total: $total}
        | to json | save --force $STATE
    ^launchctl bootout gui/(^id -u | str trim) $LABEL
}

def main []: nothing -> nothing {
    if ($STATE | path exists) { return }
    let counts: list<int> = (fingerprint)
    let done: int = ($counts | get 0)
    let total: int = ($counts | get 1)
    let missing: int = ($total - $done)
    let pct: int = ((($done * 100) / $total) | math round)
    let progress: string = (($done | into string) + "/" + ($total | into string))
    let pctText: string = (($pct | into string) + "%")
    let modes: list<record<when: bool, run: closure>> = [
        {when: ($RESULT | path exists), run: {|| finish-fire }}
        {when: ($done >= $total), run: {|| send-fire $"🧠 RAG Doc2Query: all ($progress) documents have questions" false }}
        {when: true, run: {|| send-fire $"🧠 RAG Doc2Query: ($progress) docs ($pctText) · ($missing) without questions · indexing" false }}
    ]
    do (($modes | where {|row| $row.when } | first).run)
}
