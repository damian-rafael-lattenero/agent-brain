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

let binary: BinPath = './core/build/install/agent-brain/bin/agent-brain'
let suite: SuiteAnswer = (open evals/suites/production-recall.json)
let hydeArgs: ArgList = if (($env.AB_HYDE? | default "false") == "true") { ["--hyde"] } else { [] }
let rows: RecallRows = ($suite.cases | each {|case|
    let result: QueryAnswer = (^$binary query $case.question --k 50 --relaxed ...$hydeArgs | from json)
    let matches: MatchRows = ($result.hits | enumerate | where {|hit| $hit.item.uri | str ends-with $case.uri })
    let rank: Count = if (($matches | length) > 0) { ($matches | get 0 | get index) + 1 } else { 0 }
    let expectedUris: UriList = (($case.alternateUris? | default []) | prepend $case.uri)
    let answer: Flag = ($expectedUris | any {|expected|
        $result.hits | any {|hit| $hit.uri | str ends-with $expected }
    })
    let needles: NeedleList = ($case.needles? | default [])
    let evidence: Flag = (($needles | length) > 0) and ($result.hits | any {|hit|
        $needles | all {|needle| $hit.content | str lowercase | str contains ($needle | str lowercase) }
    })
    {
        id: $case.id
        expected: ($case.uri | str replace '/Users/lattenero/Projects/' '')
        rank50: $rank
        in5: ($rank > 0 and $rank <= 5)
        evidence: $evidence
        answer: $answer
    }
})
let candidate50: Count = ($rows | where {|row| $row.rank50 > 0 } | length)
let answer50: Count = ($rows | where {|row| $row.answer } | length)
let target5: Count = ($rows | where {|row| $row.in5 } | length)
let evidence50: Count = ($rows | where {|row| $row.evidence } | length)
{
    total: ($rows | length)
    candidateRecall50: $candidate50
    candidateRecall50Answer: $answer50
    candidateRecall50Evidence: $evidence50
    targetRecall5: $target5
    absentAt50: ($rows | where {|row| $row.rank50 == 0 } | select id expected)
    presentBeyond5: ($rows | where {|row| $row.rank50 > 5 } | select id expected rank50)
} | to json
