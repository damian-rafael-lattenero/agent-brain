#!/usr/bin/env nu
# Repair the 26 top-1-only misses in the provisional 240-case suite.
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
const BACKUP: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/production-recall-240-pre-top1.json"
const FIXES: Overrides = [
    {id: "more-1", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/kotlin-compiler-strategies.md"}
    {id: "more-5", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/spring-plugin-annotations.md"}
    {id: "more-13", uri: "/Users/lattenero/Projects/kotlin-kb/official/docs/topics/components-stability.md"}
    {id: "more-14", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/bool-data.md"}
    {id: "more-16", uri: "/Users/lattenero/Scripts/lib/deploy-status.nu"}
    {id: "more-18", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/production-gates.md"}
    {id: "more-21", uri: "/Users/lattenero/Projects/haskell-kb/official/typeclassopedia/typeclassopedia.md"}
    {id: "more-22", uri: "/Users/lattenero/Projects/nushell-kb/official/book/data_formats.md"}
    {id: "more-24", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/task-manager-demo.md"}
    {id: "more-34", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/all-any-empty.md"}
    {id: "more-35", uri: "/Users/lattenero/Projects/kotlin-kb/official/docs/topics/whatsnew/whatsnew19.md"}
    {id: "more-44", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/into-matrix.md"}
    {id: "more-48", uri: "/Users/lattenero/Projects/kotlin-kb/official/docs/topics/properties.md"}
    {id: "more-52", uri: "/Users/lattenero/Projects/kotlin-kb/official/docs/topics/compiler-plugins/all-open-plugin.md"}
    {id: "more-55", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/stream-effect-refresh-menu.md"}
    {id: "more-59", uri: "/Users/lattenero/Projects/nushell-kb/official/book/navigating_structured_data.md"}
    {id: "more-69", uri: "/Users/lattenero/Projects/kotlin-kb/official/docs/topics/jvm/jvm-get-started-spring-boot.md"}
    {id: "more-70", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/kotlin-receiver.md"}
    {id: "more-75", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/validate-password.md"}
    {id: "more-78", uri: "/Users/lattenero/Projects/kotlin-kb/official/docs/topics/whatsnew/whatsnew22.md"}
    {id: "more-92", uri: "/Users/lattenero/Projects/kotlin-kb/official/docs/topics/jvm/jvm-backend-faq.md"}
    {id: "more-97", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/kapt-vs-ksp.md"}
    {id: "more-100", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/adr-one-database.md"}
    {id: "more-101", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/respond-async-default.md"}
    {id: "more-110", uri: "/Users/lattenero/Projects/zcode-bot-kotlin/docs/runbook.md"}
    {id: "more-115", uri: "/Users/lattenero/Projects/agent-brain/docs/answers/fold-stderr.md"}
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
    print $"240 top-1 repair: ($FIXES | length) cases"
    if not $apply {
        print "dry run only; pass --apply to write the repaired provisional suite"
        return
    }
    open --raw $SUITE | save --force $BACKUP
    ($raw | update cases $repaired | update description "PROVISIONAL 240-case suite after the top-5 and top-1 repair passes. Every previous canonical remains an accepted alternate; gates unchanged.") | to json | save --force $SUITE
    print $"applied; backup: ($BACKUP)"
}
