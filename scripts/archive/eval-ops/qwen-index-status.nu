#!/opt/homebrew/bin/nu
# One-shot status read for the Qwen3 A/B index. No polling and no sleeps:
# each invocation samples the engine, database and logs once and writes one line.
const RESULT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/go-qwen-reindex-result.json"
const OUT_LOG: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/go-qwen-run.out.log"
const ERR_LOG: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/go-qwen-run.err.log"
const STATUS_LOG: string = "/Users/lattenero/Library/Logs/qwen-index-status.log"
const LABEL: string = "com.zcode.brain-qwen-index"

type DbSample = record<documents: int, chunks: int, freshest: string, elapsedS: int>
type JobSample = record<pid: int, exitCode: int, running: bool>
type StateRule = record<when: bool, label: string>

def job-state []: nothing -> JobSample {
    let raw: string = (^launchctl list | lines | where {|line| $line | str contains $LABEL } | get -o 0 | default '')
    if $raw == '' { return {pid: -1, exitCode: -1, running: false} }
    let parts: list<string> = ($raw | split row "\t")
    let pid: int = try { $parts.0 | into int } catch { -1 }
    let exitCode: int = try { $parts.1 | into int } catch { -1 }
    {pid: $pid, exitCode: $exitCode, running: ($pid > 0)}
}

def db-sample []: nothing -> DbSample {
    let row: string = (do {
        ^docker exec -i agent-brain-pg psql -U brain -d agent_brain_go_qwen -t -A -c "select count(*) || '|' || coalesce((select count(*) from chunks),0) || '|' || coalesce(max(updated_at)::text,'-') || '|' || coalesce(extract(epoch from (max(created_at)-min(created_at)))::int,0) from documents;"
    } | complete).stdout | str trim
    let parts: list<string> = ($row | split row '|')
    if ($parts | length) < 4 {
        {documents: -1, chunks: -1, freshest: "query failed", elapsedS: 0}
    } else {
        {
            documents: ($parts.0 | into int)
            chunks: ($parts.1 | into int)
            freshest: $parts.2
            elapsedS: ($parts.3 | into int)
        }
    }
}

def error-report []: nothing -> string {
    if not ($ERR_LOG | path exists) { return 'errors unknown (log missing)' }
    let found: record = (do { ^rg -c 'WARN|ERROR|index-failed|Exception|failed' $ERR_LOG } | complete)
    if $found.exit_code != 0 { return 'errors 0' }
    let last: string = (^rg 'WARN|ERROR|index-failed|Exception|failed' $ERR_LOG | lines | last)
    $"errors ($found.stdout | str trim) · last: ($last | str substring 0..160)"
}

def leg-report []: nothing -> string {
    if not ($OUT_LOG | path exists) { return 'leg unknown' }
    let lines: list<string> = (open --raw $OUT_LOG | lines | where {|line| $line | str starts-with '==>' })
    if ($lines | is-empty) { 'leg unknown' } else { $lines | last }
}

def main []: nothing -> nothing {
    let job: JobSample = (job-state)
    let db: DbSample = (db-sample)
    let target: int = try {
        (do {
            ^docker exec -i agent-brain-pg psql -U brain -d agent_brain -t -A -c "select count(*) from documents;"
        } | complete).stdout | str trim | into int
    } catch { 2298 }
    let rate: float = if $db.elapsedS > 0 { $db.documents / $db.elapsedS * 60 } else { 0.0 }
    let deficit: int = $target - $db.documents
    let remaining: int = ([$deficit, 0] | math max)
    let eta: string = if $rate > 0.0 { (($remaining / $rate) | math round --precision 1 | into string) + " min" } else { 'unknown' }
    let pct: string = if $target > 0 { (($db.documents / $target * 100) | math round --precision 1 | into string) + "%" } else { '?' }
    let process: string = if $job.running {
        let ps: string = (do { ^ps -p $job.pid -o pid=,etime=,%cpu=,rss= } | complete).stdout | str trim
        $"running · ($ps)"
    } else {
        $"stopped · exit ($job.exitCode)"
    }
    let complete: bool = ($RESULT | path exists)
    let rules: list<StateRule> = [
        {when: $complete, label: 'COMPLETE'}
        {when: (not $complete and $job.running), label: 'RUNNING'}
        {when: true, label: 'STOPPED'}
    ]
    let state: string = ($rules | where when | first | get label)
    let message: string = [
        $"Qwen index: ($state) · ($process)"
        $"docs ($db.documents)/($target) ($pct) · chunks ($db.chunks) · rate ($rate | math round --precision 1) per min · ETA ($eta) · freshest ($db.freshest)"
        (error-report)
        (leg-report)
    ] | str join ' · '
    print $message
    $message | save --append $STATUS_LOG
}
