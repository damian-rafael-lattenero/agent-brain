#!/usr/bin/env nu
# Build the fresh 120-case development suite from cached Doc2Query questions.
# aliases: strict

type Id = string
type Uri = string
type Question = string
type Text = string
type Count = int
type FilePath = path
type Ids = list<Id>
type Questions = list<Question>
type Uris = list<Uri>
type Case = record<id: Id, question: Question, uri: Uri>
type Cases = list<Case>
type SuiteCase = record<type: Text, id: Id, question: Question, uri: Uri, needles: list<string>, alternateUris: Uris>
type SuiteCases = list<SuiteCase>
type Suite = record<name: Text, kind: Text, gate: float, live: bool, description: Text, cases: SuiteCases>

const CASES: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/dev-cases.json"
const OUT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/dev-120.json"
const TOTAL: Count = 120

def main []: nothing -> nothing {
    let cases: Cases = (open $CASES)
    if ($cases | length) != $TOTAL { error make {msg: $"dev cases = ($cases | length), expected ($TOTAL)"} }
    let missing: Cases = ($cases | where {|case| not ($case.uri | path exists)})
    if not ($missing | is-empty) { error make {msg: $"missing source files: ($missing | get uri | str join ', ')"} }
    let duplicateIds: Ids = ($cases | get id | group-by --to-table | where {|row| ($row.items | length) > 1} | get group)
    let duplicateQuestions: Questions = ($cases | get question | group-by --to-table | where {|row| ($row.items | length) > 1} | get group)
    if not ($duplicateIds | is-empty) { error make {msg: $"duplicate ids: ($duplicateIds | str join ', ')"} }
    if not ($duplicateQuestions | is-empty) { error make {msg: $"duplicate questions: ($duplicateQuestions | str join ' | ')"} }
    let suiteCases: SuiteCases = ($cases | each {|case| {
        type: "recall"
        id: $case.id
        question: $case.question
        uri: $case.uri
        needles: []
        alternateUris: []
    }})
    let suite: Suite = {
        name: "production-recall-dev-120"
        kind: "recall"
        gate: 0.0
        live: true
        description: "Fresh 120-question development split from the go-qwen Doc2Query cache, disjoint from production-recall and every frozen holdout. No needles; used only for ranking A/B."
        cases: $suiteCases
    }
    $suite | to json | save --force $OUT
    print $"dev suite: ($suiteCases | length) cases"
    print $OUT
}
