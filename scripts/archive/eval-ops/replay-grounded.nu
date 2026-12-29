#!/usr/bin/env nu

const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/intent-concepts.json"

type ReplayRow = record<id: string, ok: bool, citedExpected: bool, supported: bool>

def normalize [text: string]: nothing -> string {
    $text | str lowercase | str replace --regex '\s+' ' ' | str trim
}

def main [report: path]: nothing -> nothing {
    let suite: record = (open $SUITE)
    let data: record = (open --raw $report | from json)
    let rows: list<ReplayRow> = ($suite.cases | each {|spec|
        let found: record = ($data.cases | where {|case| $case.id == $spec.id } | first)
        let citations: list<string> = ($found.citedUris? | default [])
        let expected: list<string> = ([$spec.uri] ++ ($spec.alternateUris? | default []))
        let citedExpected: bool = ($expected | any {|want| $citations | any {|uri| $uri | str ends-with $want } })
        let answer: string = (normalize ($found.answer? | default ""))
        let supported: bool = ($spec.needles | any {|needle| $answer | str contains (normalize $needle) })
        {id: $spec.id, ok: ($citedExpected and $supported), citedExpected: $citedExpected, supported: $supported}
    })
    let failures: list<ReplayRow> = ($rows | where {|row| not $row.ok })
    print $"($report | path basename): ($rows | where ok | length)/($rows | length)"
    if not ($failures | is-empty) {
        print ($failures | table)
    }
}
