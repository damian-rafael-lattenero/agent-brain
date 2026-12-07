#!/opt/homebrew/bin/nu
# Candidate-depth diagnostic for the live production-recall suite. For every
# case it asks the real CLI for the top 50 and records the expected document's
# rank. This separates the two failure classes:
#   rank50 == 0  -> the corpus/embedding never produced the document (recall)
#   rank50 6..50 -> the document was a candidate but fusion/ranking lost it
# Run from the repository root with the brain up. Read-only.
#
# aliases: strict

export type BinPath = string
export type Count = int
export type Flag = bool
export type ArgList = list<string>
export type UriList = list<string>
export type NeedleList = list<string>
export type RecallRow = record<id: string, expected: string, rank50: int, in5: bool, evidence: bool, answer: bool>
export type RecallRows = list<RecallRow>

# boundary: the curated suite file is JSON; cases and their needles/alternates are read.
export type SuiteAnswer = any

# boundary: the query CLI's answer is untrusted JSON; hits are iterated once.
export type QueryAnswer = any

# boundary: one hit is untrusted JSON; uri and content are read.
export type QueryHit = any

export type MatchRow = record<index: int, item: QueryHit>
export type MatchRows = list<MatchRow>

export type MatchRow = record<index: int, item: QueryHit>
export type MatchRows = list<MatchRow>
export type UriText = string
export type HitRows = list<QueryHit>
export type AbsentRow = record<id: string, expected: string>
export type AbsentRows = list<AbsentRow>
export type BeyondRow = record<id: string, expected: string, rank50: int>
export type BeyondRows = list<BeyondRow>
export type RecallSummary = record<total: Count, candidateRecall50: Count, candidateRecall50Answer: Count, candidateRecall50Evidence: Count, targetRecall5: Count, absentAt50: AbsentRows, presentBeyond5: BeyondRows>

# boundary: one suite case is untrusted JSON; id, question, uri, needles and alternateUris are read.
export type CaseAnswer = any

# The expected document's rank in the top 50: first suffix match, 1-based, 0 = absent.
export def rank-of [hits: HitRows, uri: UriText]: nothing -> Count {
    let matches: MatchRows = ($hits | enumerate | where {|hit| $hit.item.uri | str ends-with $uri })
    if (($matches | length) > 0) { ($matches | get 0 | get index) + 1 } else { 0 }
}

# The answer leg: any curated uri (canonical or alternate) appears at any depth.
export def answer-found [hits: HitRows, expectedUris: UriList]: nothing -> Flag {
    $expectedUris | any {|expected| $hits | any {|hit| $hit.uri | str ends-with $expected } }
}

# The evidence leg: one hit carries EVERY needle, case-insensitively; no
# needles declared means no evidence to claim.
export def evidence-found [hits: HitRows, needles: NeedleList]: nothing -> Flag {
    (($needles | length) > 0) and ($hits | any {|hit|
        $needles | all {|needle| $hit.content | str lowercase | str contains ($needle | str lowercase) }
    })
}

# One case's row, from the CLI's hits.
export def recall-row [case: CaseAnswer, hits: HitRows]: nothing -> RecallRow {
    let rank: Count = (rank-of $hits $case.uri)
    let expectedUris: UriList = (($case.alternateUris? | default []) | prepend $case.uri)
    let needles: NeedleList = ($case.needles? | default [])
    {
        id: $case.id
        expected: ($case.uri | str replace '/Users/lattenero/Projects/' '')
        rank50: $rank
        in5: ($rank > 0 and $rank <= 5)
        evidence: (evidence-found $hits $needles)
        answer: (answer-found $hits $expectedUris)
    }
}

# The run's summary: the two candidate depths, the answer/evidence legs and
# the two failure classes (absent at 50, present beyond 5).
export def summarise [rows: RecallRows]: nothing -> RecallSummary {
    {
        total: ($rows | length)
        candidateRecall50: ($rows | where {|row| $row.rank50 > 0 } | length)
        candidateRecall50Answer: ($rows | where {|row| $row.answer } | length)
        candidateRecall50Evidence: ($rows | where {|row| $row.evidence } | length)
        targetRecall5: ($rows | where {|row| $row.in5 } | length)
        absentAt50: ($rows | where {|row| $row.rank50 == 0 } | select id expected)
        presentBeyond5: ($rows | where {|row| $row.rank50 > 5 } | select id expected rank50)
    }
}

def main []: nothing -> nothing {
    let binary: BinPath = './core/build/install/agent-brain/bin/agent-brain'
    let suite: SuiteAnswer = (open evals/suites/production-recall.json)
    let hydeArgs: ArgList = if (($env.AB_HYDE? | default "false") == "true") { ["--hyde"] } else { [] }
    let rows: RecallRows = ($suite.cases | each {|case|
        let result: QueryAnswer = (^$binary query $case.question --k 50 --relaxed ...$hydeArgs | from json)
        recall-row $case $result.hits
    })
    print (summarise $rows | to json)
}
