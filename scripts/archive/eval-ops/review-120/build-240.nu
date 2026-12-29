#!/usr/bin/env nu
# Build the provisional 240-case suite from the current 120 plus 120 cached
# Doc2Query source questions.
# aliases: strict

type Id = string
type Uri = string
type Question = string
type Needle = string
type Text = string
type Count = int
type Flag = bool
type FilePath = path
type Ids = list<Id>
type Uris = list<Uri>
type Questions = list<Question>
type Needles = list<Needle>
type NewCase = record<id: Id, question: Question, uri: Uri>
type NewCases = list<NewCase>
type RecallSpec = record<type: Text, id: Id, question: Question, uri: Uri, needles: Needles, alternateUris: Uris>
type RecallSpecs = list<RecallSpec>
# boundary: the shipped suite is trusted local JSON; its fields are merged as-is.
type Untrusted = any

const PRODUCTION: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const MORE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/more-cases.json"
const OUT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/production-recall-240-provisional.json"
const BASE_COUNT: Count = 120
const MORE_COUNT: Count = 120
const TOTAL: Count = 240

def main []: nothing -> nothing {
    let production: Untrusted = (open $PRODUCTION)
    let more: NewCases = (open $MORE)
    if ($production.cases | length) != $BASE_COUNT {
        error make {msg: $"base suite has ($production.cases | length) cases, expected ($BASE_COUNT)"}
    }
    if ($more | length) != $MORE_COUNT {
        error make {msg: $"more cases = ($more | length), expected ($MORE_COUNT)"}
    }
    let missing: NewCases = ($more | where {|case| not ($case.uri | path exists)})
    if not ($missing | is-empty) {
        error make {msg: $"missing source files: ($missing | get uri | str join ', ')"}
    }
    let specs: RecallSpecs = ($more | each {|case| $case | insert type "recall" | insert needles [] | insert alternateUris []})
    let cases: Untrusted = ($production.cases ++ $specs)
    let duplicateIds: Ids = ($cases | get id | group-by --to-table | where {|row| ($row.items | length) > 1} | get group)
    let duplicateQuestions: Questions = ($cases | get question | group-by --to-table | where {|row| ($row.items | length) > 1} | get group)
    if ($cases | length) != $TOTAL {
        error make {msg: $"merged case count is ($cases | length), expected ($TOTAL)"}
    }
    if not ($duplicateIds | is-empty) {
        error make {msg: $"duplicate ids: ($duplicateIds | str join ', ')"}
    }
    if not ($duplicateQuestions | is-empty) {
        error make {msg: $"duplicate questions: ($duplicateQuestions | str join ' | ')"}
    }
    let suite: Untrusted = ($production | update cases $cases | update description "PROVISIONAL 240-case suite: the repaired 120-case production row plus 120 cached Doc2Query questions sampled from agent_brain_go_qwen, disjoint from every existing suite URI and question. Gates unchanged at 0.6/0.7/0.8/0.85.")
    $suite | to json | save --force $OUT
    print $"provisional 240: ($cases | length) cases · base ($production.cases | length) · more ($specs | length)"
    print $OUT
}
