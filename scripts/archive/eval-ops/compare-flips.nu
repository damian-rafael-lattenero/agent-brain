#!/usr/bin/env nu

# Per-case flip table between two production-recall reports: which canonical
# targets the candidate won, which it lost, and what moved (final rank or
# candidate rank). Read-only. Logs each step.

type CaseState = record<id: string, ok: bool, rank: int, candidateRank: int, top: string>
type CaseStates = list<CaseState>
type Flip = record<id: string, from: bool, to: bool, fromRank: int, toRank: int, fromCandidate: int, toCandidate: int, verdict: string>
type Flips = list<Flip>
type Totals = record<label: string, target: int, total: int>

def states [path: path]: nothing -> CaseStates {
    open --raw $path
        | from json
        | get cases
        | each {|c|
            {
                id: $c.id,
                ok: $c.ok,
                rank: ($c.rank? | default 0 | into int),
                candidateRank: ($c.candidateRank? | default 0 | into int),
                top: ($c.topUri? | default "" | into string),
            }
        }
}

def verdictFor [from: bool, to: bool]: nothing -> string {
    let rows: list<record<matches: bool, verdict: string>> = [
        {matches: (($from == false) and ($to == true)), verdict: "win"}
        {matches: (($from == true) and ($to == false)), verdict: "loss"}
    ]
    let hits: list<string> = ($rows | where {|row| $row.matches } | get verdict)
    if ($hits | is-empty) { "kept" } else { $hits | first }
}

def main [baseline: path, candidate: path]: nothing -> nothing {
    print "[1/4] loading both reports"
    let before: CaseStates = (states $baseline)
    let after: CaseStates = (states $candidate)
    let totals: list<Totals> = [
        {label: "baseline", target: ($before | where {|c| $c.ok } | length), total: ($before | length)}
        {label: "candidate", target: ($after | where {|c| $c.ok } | length), total: ($after | length)}
    ]
    print ($totals | to json)

    print "[2/4] building the flip table"
    let flips: Flips = ($before | each {|old|
        let match: CaseState = ($after | where {|c| $c.id == $old.id } | get 0)
        {
            id: $old.id,
            from: $old.ok,
            to: $match.ok,
            fromRank: $old.rank,
            toRank: $match.rank,
            fromCandidate: $old.candidateRank,
            toCandidate: $match.candidateRank,
            verdict: (verdictFor $old.ok $match.ok),
        }
    })

    print "[3/4] summarizing"
    let wins: int = ($flips | where verdict == "win" | length)
    let losses: int = ($flips | where verdict == "loss" | length)
    print ({wins: $wins, losses: $losses} | to json)

    print "[4/4] changed cases"
    let changed: Flips = ($flips | where {|f| ($f.verdict != "kept") or ($f.fromRank != $f.toRank) })
    print ($changed | select verdict id fromRank toRank fromCandidate toCandidate | to md)
}
