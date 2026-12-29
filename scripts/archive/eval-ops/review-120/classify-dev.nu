#!/usr/bin/env nu
# Classify each dev miss by the retrieval stage that lost the expected URI.
# aliases: strict

type Id = string
type Uri = string
type Text = string
type Flag = bool
type Count = int
type Rank = int
type FilePath = path
type MaybeInt = oneof<Rank, nothing>
type Ranks = list<Rank>
type TracedHit = record<uri: Uri, rank: Rank>
type Hits = list<TracedHit>
type LegTrace = record<hits: Hits>
type Legs = list<LegTrace>
type Trace = record<legs: Legs, fused: Hits, final: Hits>
type Case = record<id: Id, question: Text, rank: MaybeInt, candidateRank: MaybeInt, expectedUri: Uri, trace: Trace>
type Cases = list<Case>
type MissRow = record<id: Id, category: Text, finalRank: Rank, fusedRank: Rank, legRank: Rank, candidateRank: Rank>
type MissRows = list<MissRow>
type CountRow = record<category: Text, cases: Count>
type CountRows = list<CountRow>
type CategoryRule = record<category: Text, when: Flag>
type CategoryRules = list<CategoryRule>
# boundary: the local eval report is untrusted JSON; its named fields are read once.
type Untrusted = any

const REPORT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs/dev-baseline-report.json"

def rank-of [hits: Hits, uri: Uri]: nothing -> Rank {
    let found: Ranks = ($hits | where {|hit| $hit.uri | str ends-with $uri} | get rank)
    if ($found | is-empty) { 999 } else { $found | math min }
}

def best-leg-rank [legs: Legs, uri: Uri]: nothing -> Rank {
    let ranks: Ranks = ($legs | each {|leg| rank-of $leg.hits $uri} | where {|rank| $rank < 999})
    if ($ranks | is-empty) { 999 } else { $ranks | math min }
}

def category-of [case: Case]: nothing -> Text {
    let finalRank: Rank = (rank-of $case.trace.final $case.expectedUri)
    let fusedRank: Rank = (rank-of $case.trace.fused $case.expectedUri)
    let legRank: Rank = (best-leg-rank $case.trace.legs $case.expectedUri)
    let candidate: Rank = ($case.candidateRank | default 999)
    let rules: CategoryRules = [
        {category: "candidate_absent", when: ($candidate >= 999)}
        {category: "unexpected", when: ($finalRank <= 1)}
        {category: "top1_order", when: ($finalRank <= 5)}
        {category: "document_selection", when: ($fusedRank < 999)}
        {category: "fusion", when: ($legRank < 999)}
        {category: "relaxed_candidate_only", when: true}
    ]
    ($rules | where when | first | get category)
}

def main []: nothing -> nothing {
    let raw: Untrusted = (open $REPORT)
    let cases: Cases = ($raw.cases | each {|case| {
        id: $case.id
        question: $case.question
        rank: ($case | get -o rank | default null)
        candidateRank: ($case | get -o candidateRank | default null)
        expectedUri: $case.expectedUri
        trace: {
            legs: ($case.trace.legs | each {|leg| {hits: ($leg.hits | each {|hit| {uri: $hit.uri, rank: $hit.rank}})}})
            fused: ($case.trace.fused | each {|hit| {uri: $hit.uri, rank: $hit.rank}})
            final: ($case.trace.final | each {|hit| {uri: $hit.uri, rank: $hit.rank}})
        }
    }})
    let misses: Cases = ($cases | where {|case| ($case.rank | default 999) != 1})
    let rows: MissRows = ($misses | each {|case| {
        id: $case.id
        category: (category-of $case)
        finalRank: (rank-of $case.trace.final $case.expectedUri)
        fusedRank: (rank-of $case.trace.fused $case.expectedUri)
        legRank: (best-leg-rank $case.trace.legs $case.expectedUri)
        candidateRank: ($case.candidateRank | default 0)
    }})
    let counts: CountRows = ($rows | group-by category --to-table | each {|row| {category: $row.category, cases: ($row.items | length)}})
    print $"dev misses: ($rows | length) of ($cases | length)"
    print ($counts | to json)
    print "top-5 misses:"
    $rows | where finalRank > 5 | sort-by finalRank | table
}
