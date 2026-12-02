#!/opt/homebrew/bin/nu
# Candidate-depth diagnostic for the live production-recall suite. For every
# case it asks the real CLI for the top 50 and records the expected document's
# rank. This separates the two failure classes:
#   rank50 == 0  -> the corpus/embedding never produced the document (recall)
#   rank50 6..50 -> the document was a candidate but fusion/ranking lost it
# Run from the repository root with the brain up. Read-only.

type RecallRow = record<id: string, expected: string, rank50: int, in5: bool, evidence: bool, answer: bool>

let binary: string = './core/build/install/agent-brain/bin/agent-brain'
let suite: record = (open evals/suites/production-recall.json)
let hydeArgs: list<string> = if (($env.AB_HYDE? | default "false") == "true") { ["--hyde"] } else { [] }
let rows: list<RecallRow> = ($suite.cases | each {|case|
    let result: record = (^$binary query $case.question --k 50 --relaxed ...$hydeArgs | from json)
    let matches: list<record<index: int, item: record>> = ($result.hits | enumerate | where {|hit| $hit.item.uri | str ends-with $case.uri })
    let rank: int = if (($matches | length) > 0) { ($matches | get 0 | get index) + 1 } else { 0 }
    let expectedUris: list<string> = (($case.alternateUris? | default []) | prepend $case.uri)
    let answer: bool = ($expectedUris | any {|expected|
        $result.hits | any {|hit| $hit.uri | str ends-with $expected }
    })
    let needles: list<string> = ($case.needles? | default [])
    let evidence: bool = (($needles | length) > 0) and ($result.hits | any {|hit|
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
let candidate50: int = ($rows | where {|row| $row.rank50 > 0 } | length)
let answer50: int = ($rows | where {|row| $row.answer } | length)
let target5: int = ($rows | where {|row| $row.in5 } | length)
let evidence50: int = ($rows | where {|row| $row.evidence } | length)
{
    total: ($rows | length)
    candidateRecall50: $candidate50
    candidateRecall50Answer: $answer50
    candidateRecall50Evidence: $evidence50
    targetRecall5: $target5
    absentAt50: ($rows | where {|row| $row.rank50 == 0 } | select id expected)
    presentBeyond5: ($rows | where {|row| $row.rank50 > 5 } | select id expected rank50)
} | to json
