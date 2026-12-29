#!/usr/bin/env nu
# Join the final report with the suite to show, per top-1 miss, whether the
# first-hit document owns the case's declared evidence needles.
# aliases: strict

type Id = string
type Uri = string
type Text = string
type Flag = bool
type FilePath = path
type Needles = list<string>
type MaybeUri = oneof<string, nothing>
type MaybeFlag = oneof<bool, nothing>
type ReportCase = record<id: Id, rank: int, topUri: MaybeUri, expectedUri: MaybeUri>
type SuiteCase = record<id: Id, needles: Needles>
type SuiteCases = list<SuiteCase>
type Row = record<id: Id, hasNeedles: Flag, topOwns: MaybeFlag, topUri: MaybeUri>
type Rows = list<Row>
# boundary: the report and suite are local JSON; only the named fields are read.
type Untrusted = any

const REPORT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs/final1-report.json"
const SUITE: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"

def owns [uri: MaybeUri, needles: Needles]: nothing -> MaybeFlag {
    if ($needles | is-empty) { return null }
    let path: Uri = ($uri | default "")
    if ($path | is-empty) { return false }
    let text: Text = (try { open --raw $path | str lowercase } catch { "" })
    $needles | all {|needle| $text | str contains ($needle | str lowercase)}
}

def main []: nothing -> nothing {
    let report: Untrusted = (open $REPORT)
    let suite: Untrusted = (open $SUITE)
    let cases: SuiteCases = ($suite.cases | each {|case| {id: $case.id, needles: ($case | get -o needles | default [])}})
    let rows: Rows = ($report.cases | where {|case| $case.rank != 1} | each {|case|
        let spec: SuiteCase = ($cases | where {|candidate| $candidate.id == $case.id} | first)
        {
            id: $case.id
            hasNeedles: (not ($spec.needles | is-empty))
            topOwns: (owns $case.topUri $spec.needles)
            topUri: $case.topUri
        }
    })
    $rows | table -e
}
