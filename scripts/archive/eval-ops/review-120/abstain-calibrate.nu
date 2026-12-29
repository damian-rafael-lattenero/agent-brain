#!/usr/bin/env nu
# Calibrate the retrieval-side sufficiency signal on REAL queries: the 51
# world-trivia rows the judge marked with zero relevant chunks (out-of-domain)
# against 50 in-domain rows it marked relevant. For each, the product CLI's
# served five give the best vector similarity; the report is one row per query,
# and a threshold sweep is the receipt for the cut.
# aliases: strict

use /Users/lattenero/Scripts/lib/log.nu [log-step]

type FilePath = path
type ApiKey = string
type BinPath = path
type Text = string
type Count = int
type Class = string
type Question = string
type MaxSim = oneof<float, nothing>
type Sims = list<MaxSim>
type Floats = list<float>
type Row = record<klass: Class, question: Question>
type Rows = list<Row>
type Result = record<klass: Class, question: Question, maxSim: MaxSim>
type Results = list<Result>
type OutPath = path
type ShellRun = record<exit_code: int, stdout: string, stderr: string>
type Raw = string
type Query = string

const KEY_FILE: FilePath = "/Users/lattenero/.zcode/agent-brain/judge-api-key"
const BIN: BinPath = "/tmp/brain-kap510-base/core/build/install/agent-brain/bin/agent-brain"
const OUT: OutPath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs/abstain-calibration.json"
const SEP: Text = "|||"
const TRIVIA_SQL: Query = "select 'ood' || '|||' || replace(query, E'\n', ' ') from rag_query_log where graded and relevant_count = 0 order by at desc"
const DOMAIN_SQL: Query = "select 'in' || '|||' || replace(query, E'\n', ' ') from rag_query_log where graded and relevant_count between 1 and 5 and at > now() - interval '7 days' order by at desc limit 50"

def fetch [sql: Query]: nothing -> Rows {
    let raw: Raw = (^docker exec agent-brain-pg psql -U brain -d agent_brain_go_qwen -tA -c $sql | str trim)
    $raw | lines | each {|line| $line | split row $SEP | {klass: ($in.0), question: ($in.1)} }
}

def best-sim [question: Question]: nothing -> MaxSim {
    let r: ShellRun = (^$BIN query $question --k 5 | complete)
    if $r.exit_code != 0 { return null }
    let sims: Sims = (try { $r.stdout | from json | get hits | each {|h| ($h.similarity?) } } catch { [] })
    let known: Floats = ($sims | where {|s| $s != null })
    if ($known | is-empty) { null } else { $known | math max }
}

def main []: nothing -> nothing {
    let key: ApiKey = (open --raw $KEY_FILE | str trim)
    $env.OPENCODE_API_KEY = $key
    $env.JUDGE_API_KEY = $key
    let rows: Rows = ((fetch $TRIVIA_SQL) ++ (fetch $DOMAIN_SQL))
    log-step $"abstain calibration: ($rows | length) real queries to probe"
    let results: Results = ($rows | each {|row|
        let sim: MaxSim = (best-sim $row.question)
        let shown: Text = ($sim | default 0.0 | into string)
        log-step $"($row.klass) ($shown) / ($row.question)"
        {klass: $row.klass, question: $row.question, maxSim: $sim}
    })
    log-step $"abstain calibration: writing ($OUT)"
    $results | to json | save --force $OUT
    let ood: Count = ($results | where klass == 'ood' | length)
    let dom: Count = ($results | where klass == 'in' | length)
    print $"($ood) out-of-domain + ($dom) in-domain -> ($OUT)"
}
