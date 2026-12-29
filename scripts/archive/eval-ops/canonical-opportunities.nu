#!/usr/bin/env nu

const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"

type Opportunity = record<id: string, kind: string, hits: int, answers: int, candidates: string, canonical: string, accepted: string>

def report-case [report: path, id: string]: nothing -> record {
    open --raw $report | from json | get cases | where {|case| $case.id == $id } | first
}

def main [...reports: path]: nothing -> nothing {
    let suite: record = (open --raw $SUITE | from json)
    let rows: list<Opportunity> = ($suite.cases | each {|spec|
        let observations: list<record> = ($reports | each {|report| report-case $report $spec.id })
        let hits: int = ($observations | where {|case| ($case.rank? | default 0) > 0 } | length)
        let answers: int = ($observations | where {|case| ($case.answerRank? | default 0) > 0 } | length)
        let candidateRanks: list<int> = ($observations | each {|case| $case.candidateRank? | default 0 })
        let acceptedUris: list<string> = ([$spec.uri] ++ ($spec.alternateUris? | default []))
        let latestFinal: list<string> = ($observations | last | get trace.final | each {|hit| $hit.uri })
        let accepted: string = ($latestFinal | where {|uri| $uri in $acceptedUris } | each {|uri| $uri | path basename } | uniq | str join ", ")
        let modes: list<record<kind: string, when: bool>> = [
            {kind: "flaky-target", when: ($hits > 0)}
            {kind: "answered-alternate", when: ($answers > 0)}
            {kind: "unanswered", when: true}
        ]
        let kind: string = ($modes | where when | first | get kind)
        {
            id: $spec.id
            kind: $kind
            hits: $hits
            answers: $answers
            candidates: ($candidateRanks | each {|rank| $rank | into string } | str join "/")
            canonical: $spec.uri
            accepted: $accepted
        }
    })
    $rows | where {|row| $row.hits < 3 } | sort-by hits id | table -e
}
