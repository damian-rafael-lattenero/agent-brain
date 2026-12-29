#!/Users/lattenero/.local/bin/nu-nightly
# Per-case replay and diff of two eval reports under the CURRENT suite labels.
# Answers "which cases moved", not just "how many": a flip names the case, so
# a corpus change and a retrieval change cannot hide behind one aggregate.
type Row = record<id: string, target: bool, answer: bool, evidence: bool>
type Diff = record<id: string, basis: Row, current: Row, moved: list<string>>
const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"

def rows [report: path, suite: record]: nothing -> list<Row> {
    let r: record = (open --raw $report | from json)
    $suite.cases | each {|sc|
        let hits: list = ($r.cases | where {|x| $x.id == $sc.id })
        let present: bool = ($hits | length) > 0
        let uris: list<string> = if $present { $hits | first | get trace.final | each {|h| $h.uri } } else { [] }
        let supported: bool = if $present { ($hits | first).supportedAtK? | default false } else { false }
        let accepted: list<string> = ([$sc.uri] ++ ($sc.alternateUris? | default []))
        {
            id: $sc.id
            target: ($uris | any {|u| $u == $sc.uri })
            answer: ($accepted | any {|want| $uris | any {|u| $u == $want }})
            evidence: $supported
        }
    }
}

def totals [rows: list<Row>]: nothing -> list<int> {
    [($rows | where target | length) ($rows | where answer | length) ($rows | where evidence | length)]
}

def main [basis: path, current: path]: nothing -> nothing {
    let suite: record = (open --raw $SUITE | from json)
    let a: list<Row> = (rows $basis $suite)
    let b: list<Row> = (rows $current $suite)
    let diffs: list<Diff> = ($a | each {|row|
        let other: Row = ($b | where {|x| $x.id == $row.id } | first)
        let moved: list<string> = ([
            (if $row.target != $other.target { "target" } else { "" })
            (if $row.answer != $other.answer { "answer" } else { "" })
            (if $row.evidence != $other.evidence { "evidence" } else { "" })
        ] | where {|x| $x != "" })
        {id: $row.id, basis: $row, current: $other, moved: $moved}
    } | where {|d| ($d.moved | length) > 0 })
    print $"basis:   target/answer/evidence = (totals $a)"
    print $"current: target/answer/evidence = (totals $b)"
    $diffs | select id moved basis.target current.target basis.answer current.answer basis.evidence current.evidence | table
}
