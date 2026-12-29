#!/usr/bin/env nu
# Build the provisional 120-case suite: the shipped 59-case labels followed by
# the 61 new source questions, before the owner adjudicates their documents.
# aliases: strict

type Id = string
type Question = string
type Uri = string
type Needle = string
type CaseType = string
type SuiteName = string
type Text = string
type Count = int
type Flag = bool
type FilePath = path
type Ids = list<Id>
type Questions = list<Question>
type NewCase = record<id: Id, question: Question, uri: Uri>
type NewCases = list<NewCase>
type Needles = list<Needle>
type Uris = list<Uri>
type RecallSpec = record<type: CaseType, id: Id, question: Question, uri: Uri, needles: Needles, alternateUris: Uris>
type RecallSpecs = list<RecallSpec>
# boundary: the shipped suite file is trusted JSON, merged without reshaping its cases.
type SuiteFile = any

const PRODUCTION: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const NEW_CASES: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/new-cases.json"
const OUT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/provisional-120.json"
const NEW_COUNT: Count = 61
const TOTAL: Count = 120

def main []: nothing -> nothing {
    let production: SuiteFile = (open $PRODUCTION)
    let fresh: NewCases = (open $NEW_CASES)
    if ($fresh | length) != $NEW_COUNT {
        error make {msg: $"new-case count is ($fresh | length), expected ($NEW_COUNT)"}
    }
    let specs: RecallSpecs = ($fresh | each {|case|
        $case | insert type "recall" | insert needles [] | insert alternateUris []
    })
    let missing: NewCases = ($fresh | where {|case| not ($case.uri | path exists)})
    if not ($missing | is-empty) {
        error make {msg: $"missing source files: ($missing | get uri | str join ', ')"}
    }
    let cases: SuiteFile = ($production.cases ++ $specs)
    let duplicateIds: Ids = ($cases | get id | group-by --to-table | where {|row| ($row.items | length) > 1} | get group)
    let duplicateQuestions: Questions = ($cases | get question | group-by --to-table | where {|row| ($row.items | length) > 1} | get group)
    if ($cases | length) != $TOTAL {
        error make {msg: $"merged case count is ($cases | length), expected ($TOTAL)"}
    }
    if not ($duplicateIds | is-empty) {
        error make {msg: $"duplicate case ids: ($duplicateIds | str join ', ')"}
    }
    if not ($duplicateQuestions | is-empty) {
        error make {msg: $"duplicate questions: ($duplicateQuestions | str join ' | ')"}
    }
    let suite: SuiteFile = ($production
        | update cases $cases
        | update description "PROVISIONAL 120-case review suite: the shipped 59 labels plus 61 new source questions sampled outside every frozen holdout. The owner replaces this file's new labels through the adjudication HTML; gates remain 0.6/0.7/0.8/0.85.")
    $suite | save --force $OUT
    print $"provisional suite: ($cases | length) cases · carried ($production.cases | length) · new ($specs | length)"
    print $OUT
}
