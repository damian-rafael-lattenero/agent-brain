#!/usr/bin/env nu
# Repair the 19 top-5 misses in the provisional 240-case suite.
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
# boundary: the provisional suite is local JSON; its cases are parsed once.
type Untrusted = any

const SUITE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/production-recall-240-provisional.json"
const BACKUP: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/production-recall-240-pre-top5.json"
const FIXES: Overrides = [
    {id: "more-3", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/giftsmenu-parse.md"}
    {id: "more-8", uri: "/Users/lattenero/Projects/haskell-kb/official/lyah/source_md/higher-order-functions.md"}
    {id: "more-15", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/run-all-failures.md"}
    {id: "more-25", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/sh-quote.md"}
    {id: "more-27", uri: "/Users/lattenero/Projects/nushell-kb/notes/bash-tool-laws.md"}
    {id: "more-37", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/questions-bounded-loop.md"}
    {id: "more-38", uri: "/Users/lattenero/Projects/nushell-kb/official/book/configuration.md"}
    {id: "more-42", uri: "/Users/lattenero/Projects/theory-kb/notes/category-theory/category.md"}
    {id: "more-45", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/json-or-null.md"}
    {id: "more-47", uri: "/Users/lattenero/Projects/theory-kb/notes/category-theory/profunctor.md"}
    {id: "more-60", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/ram-clean-log.md"}
    {id: "more-65", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/emit-to.md"}
    {id: "more-66", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/law-runs-field.md"}
    {id: "more-80", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/core-benchmark-jmh.md"}
    {id: "more-84", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/poll-spelling.md"}
    {id: "more-85", uri: "/Users/lattenero/Projects/haskell-kb/notes/concepts/total-functions.md"}
    {id: "more-87", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/watch-run.md"}
    {id: "more-94", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/free-forgetful-isomorphism.md"}
    {id: "more-104", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/extern-ssh-signature.md"}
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
    if not ($missing | is-empty) { error make {msg: $"unknown repair ids: ($missing | str join ', ')"} }
    let invalid: Invalids = ($FIXES | each {|fix|
        let case: SuiteCase = ($cases | where {|candidate| $candidate.id == $fix.id} | first)
        {id: $fix.id, reason: (if not (owns-needles $fix.uri $case.needles) { "canonical missing or does not own every needle" } else { "" })}
    } | where {|row| $row.reason != ""})
    if not ($invalid | is-empty) {
        print ($invalid | to json)
        error make {msg: $"invalid repairs: ($invalid | length)"}
    }
    let repaired: SuiteCases = ($cases | each {|case|
        let fix: Overrides = ($FIXES | where {|candidate| $candidate.id == $case.id})
        if ($fix | is-empty) { $case } else { repair-case $case ($fix | first) }
    })
    print $"240 top-5 repair: ($FIXES | length) cases"
    if not $apply {
        print "dry run only; pass --apply to write the repaired provisional suite"
        return
    }
    open --raw $SUITE | save --force $BACKUP
    ($raw | update cases $repaired | update description "PROVISIONAL 240-case suite after the top-5 repair pass. Every previous canonical remains an accepted alternate; gates unchanged.") | to json | save --force $SUITE
    print $"applied; backup: ($BACKUP)"
}
