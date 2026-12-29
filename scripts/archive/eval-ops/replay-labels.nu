#!/Users/lattenero/.local/bin/nu-nightly
# Replay the CURRENT suite labels over an old eval report's final top-k traces.
# The py-free purge and the alternate fixes changed the scoreboard, so the
# historical receipts must be re-scored on the same labels the new runs use.
# Canonical target and multi-URI answer are exact from the stored traces;
# evidence is the report's own needle flag (needle matching is label-free).
type ReplayRow = record<id: string, target: bool, answer: bool, evidence: bool>
type ReplayResult = record<report: string, total: int, target: int, answer: int, evidence: int>
type FinalCase = record<id: string, uris: list<string>, supported: bool>
const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"

def replay [report: path, suite: record]: nothing -> ReplayResult {
    let r: record = (open --raw $report | from json)
    let finalBy: list<FinalCase> = ($r.cases | each {|c|
        {id: $c.id, uris: ($c.trace?.final? | default [] | each {|h| $h.uri }), supported: ($c.supportedAtK? | default false)}
    })
    let rows: list<ReplayRow> = ($suite.cases | each {|sc|
        let hits = ($finalBy | where {|x| $x.id == $sc.id })
        let present: bool = ($hits | length) > 0
        let uris: list<string> = if $present { $hits | first | get uris } else { [] }
        let supported: bool = if $present { $hits | first | get supported } else { false }
        let accepted: list<string> = ([$sc.uri] ++ ($sc.alternateUris? | default []))
        {
            id: $sc.id
            target: ($uris | any {|u| $u == $sc.uri })
            answer: ($accepted | any {|want| $uris | any {|u| $u == $want }})
            evidence: $supported
        }
    })
    {
        report: ($report | path basename)
        total: ($rows | length)
        target: ($rows | where target | length)
        answer: ($rows | where answer | length)
        evidence: ($rows | where evidence | length)
    }
}

def main [...reports: path]: nothing -> string {
    let suite: record = (open --raw $SUITE | from json)
    let results: list<ReplayResult> = ($reports | each {|report| replay $report $suite })
    $results | table
    $results | to json --raw
}
