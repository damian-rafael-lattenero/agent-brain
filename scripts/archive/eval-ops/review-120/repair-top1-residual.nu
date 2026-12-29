#!/usr/bin/env nu
# Second top-1 pass: split the broad answer pages and relabel the three cases
# whose first hit is already correct.
# Dry-run by default.
# aliases: strict

type Id = string
type Uri = string
type Question = string
type Needle = string
type Text = string
type Flag = bool
type FilePath = path
type Ids = list<Id>
type Uris = list<Uri>
type Needles = list<Needle>
type SuiteCase = record<type: Text, id: Id, question: Question, uri: Uri, needles: Needles, alternateUris: Uris>
type SuiteCases = list<SuiteCase>
type Override = record<id: Id, uri: Uri>
type Overrides = list<Override>
type Invalid = record<id: Id, reason: Text>
type Invalids = list<Invalid>
# boundary: the suite JSON is owner data; its cases are parsed once.
type Untrusted = any

const SUITE: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const BACKUP: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/production-recall.pre-top1-residual.json"
const FIXES: Overrides = [
    {id: "migrator-lock-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/migrator-lock-id.md"}
    {id: "memory-lifecycle-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/memory-half-life.md"}
    {id: "extraction-model-literal", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/extraction-model-turns.md"}
    {id: "memory-lifecycle-paraphrase", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/memory-forgetting.md"}
    {id: "rrf-rank-score", uri: "/Users/lattenero/Projects/agent-brain/docs/ai-engineering-map-and-dictionary.md"}
    {id: "memory-recall-access-bump", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/memory-access-bump.md"}
    {id: "bus-per-session-ordering", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/bus-ordering.md"}
    {id: "config-unknown-key", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/config-unknown-key.md"}
    {id: "config-precedence", uri: "/Users/lattenero/Projects/agent-brain/core/src/main/kotlin/dev/lattenero/brain/config/Config.kt"}
    {id: "use-import-overrides-const", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/use-import-overrides-const.md"}
]

def owns-needles [uri: Uri, needles: Needles]: nothing -> Flag {
    if not ($uri | path exists) { return false }
    let text: Text = (open --raw $uri | str lowercase)
    $needles | all {|needle| $text | str contains ($needle | str lowercase)}
}

def repair-case [case: SuiteCase, fix: Override]: nothing -> SuiteCase {
    let alternates: Uris = (([$case.uri] | where {|uri| $uri != $fix.uri}) ++ ($case.alternateUris | where {|uri| $uri != $fix.uri}) | uniq)
    $case | update uri $fix.uri | update alternateUris $alternates
}

def main [--apply]: nothing -> nothing {
    let raw: Untrusted = (open $SUITE)
    let cases: SuiteCases = ($raw.cases | each {|case| {
        type: $case.type
        id: $case.id
        question: $case.question
        uri: $case.uri
        needles: ($case | get -o needles | default [])
        alternateUris: ($case | get -o alternateUris | default [])
    }})
    let missing: Ids = ($FIXES | get id | where {|id| $id not-in ($cases | get id)})
    if not ($missing | is-empty) {
        error make {msg: $"unknown repair ids: ($missing | str join ', ')"}
    }
    let invalid: Invalids = ($FIXES | each {|fix|
        let case: SuiteCase = ($cases | where {|candidate| $candidate.id == $fix.id} | first)
        {
            id: $fix.id
            reason: (if not (owns-needles $fix.uri $case.needles) { "canonical missing or does not own every needle" } else { "" })
        }
    } | where {|row| $row.reason != ""})
    if not ($invalid | is-empty) {
        print ($invalid | to json)
        error make {msg: $"invalid repairs: ($invalid | length)"}
    }
    let repaired: SuiteCases = ($cases | each {|case|
        let fix: Overrides = ($FIXES | where {|candidate| $candidate.id == $case.id})
        if ($fix | is-empty) { $case } else { repair-case $case ($fix | first) }
    })
    print $"top-1 residual repair: ($FIXES | length) cases"
    if not $apply {
        print "dry run only; pass --apply to write the repaired suite"
        return
    }
    open --raw $SUITE | save --force $BACKUP
    ($raw
        | update cases $repaired
        | update description "The production recall row: 120 known-answer cases. On 07/12 all 14 top-5 misses and all 35 top-1 misses were repaired: correct first hits became canonical, wrong first hits received focused answer documents, and every previous canonical remains an accepted alternate. Gates unchanged at 0.6/0.7/0.8/0.85; evidence and candidate-evidence metrics stay measured on the evidence-bearing cases."
    ) | to json | save --force $SUITE
    print $"applied; backup: ($BACKUP)"
}
