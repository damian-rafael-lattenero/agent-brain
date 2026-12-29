#!/usr/bin/env nu
# Validate the owner's 120-case document decisions and, only with --apply,
# write the final production-recall suite. Dry-run by default.
# aliases: strict

type Id = string
type Uri = string
type Question = string
type Needle = string
type Text = string
type Status = string
type Count = int
type Flag = bool
type FilePath = path
type Ids = list<Id>
type Uris = list<Uri>
type Needles = list<Needle>
type MaybeUri = oneof<string, nothing>
type Decision = record<id: Id, question: Question, currentCanonical: MaybeUri, status: Status, primaryUri: MaybeUri, note: Text>
type Decisions = list<Decision>
type ReviewFile = record<schema: Text, suite: Text, runId: Id, decisions: Decisions>
type SuiteCase = record<type: Text, id: Id, question: Question, uri: Uri, needles: Needles, alternateUris: Uris>
type SuiteCases = list<SuiteCase>
type Resolution = record<id: Id, status: Status, oldUri: Uri, newUri: MaybeUri, valid: Flag, reason: Text>
type Resolutions = list<Resolution>
type ReportFile = record<runId: Id>
type Check = record<fail: Flag, message: Text>
type Checks = list<Check>
type Branch = record<pick: Flag, apply: closure>
type Branches = list<Branch>
# boundary: the review export, suite and report are untrusted JSON; the named fields are parsed once.
type Untrusted = any

const PROVISIONAL: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/provisional-120.json"
const NEW_CASES: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/new-cases.json"
const REPORT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs/baseline-report.json"
const SUITE: FilePath = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const BACKUP: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/production-recall.pre-120-review.json"
const TOTAL: Count = 120

def has-content [uri: Uri]: nothing -> Flag {
    if not ($uri | path exists) {
        return false
    }
    if ($uri | path type) != "file" {
        return false
    }
    try { (open --raw $uri | str trim | is-not-empty) } catch { false }
}

def chosen-uri [decision: Decision, case: SuiteCase]: nothing -> MaybeUri {
    match $decision.status {
        "keep" => $case.uri,
        "replace" => $decision.primaryUri,
        _ => null,
    }
}

def reason-of [questionOk: Flag, currentOk: Flag, statusOk: Flag, chosen: MaybeUri, fileOk: Flag]: nothing -> Text {
    let checks: Checks = [
        {fail: (not $questionOk), message: "question changed since review"}
        {fail: (not $currentOk), message: "current canonical changed since review"}
        {fail: (not $statusOk), message: "unresolved or unknown status"}
        {fail: ($chosen == null), message: "no selected document"}
        {fail: (not $fileOk), message: "selected document missing, not a file, or empty"}
    ]
    let failed: Checks = ($checks | where fail | first 1)
    if ($failed | is-empty) { "" } else { $failed | get 0.message }
}

def resolution-of [decision: Decision, case: SuiteCase]: nothing -> Resolution {
    let chosen: MaybeUri = (chosen-uri $decision $case)
    let currentOk: Flag = ($decision.currentCanonical == $case.uri)
    let questionOk: Flag = ($decision.question == $case.question)
    let statusOk: Flag = ($decision.status in ["keep" "replace"])
    let fileOk: Flag = (if $chosen == null { false } else { has-content $chosen })
    let reason: Text = (reason-of $questionOk $currentOk $statusOk $chosen $fileOk)
    {
        id: $decision.id
        status: $decision.status
        oldUri: $case.uri
        newUri: $chosen
        valid: ($reason == "")
        reason: $reason
    }
}

def replace-case [case: SuiteCase, chosen: Uri]: nothing -> SuiteCase {
    let alternates: Uris = ([$case.uri] ++ ($case.alternateUris | where {|uri| $uri != $chosen}) | uniq)
    $case | update uri $chosen | update alternateUris $alternates
}

def final-case [case: SuiteCase, newIds: Ids, resolutions: Resolutions]: nothing -> SuiteCase {
    let resolution: Resolution = ($resolutions | where {|row| $row.id == $case.id} | first)
    let fresh: Flag = ($case.id in $newIds)
    let chosen: Uri = ($resolution.newUri | default $case.uri)
    let branches: Branches = [
        {pick: $fresh, apply: {|| $case | update uri $chosen | update alternateUris []}}
        {pick: ($chosen == $case.uri), apply: {|| $case}}
        {pick: true, apply: {|| replace-case $case $chosen}}
    ]
    let branch: Branch = ($branches | where pick | first)
    do $branch.apply
}

def main [--review: FilePath, --apply]: nothing -> nothing {
    let reviewRaw: Untrusted = (open $review)
    let review: ReviewFile = {
        schema: $reviewRaw.schema
        suite: $reviewRaw.suite
        runId: $reviewRaw.runId
        decisions: ($reviewRaw.decisions | each {|decision| {
            id: $decision.id
            question: $decision.question
            currentCanonical: ($decision | get -o currentCanonical | default null)
            status: $decision.status
            primaryUri: ($decision | get -o primaryUri | default null)
            note: ($decision | get -o note | default "")
        }})
    }
    let suiteRaw: Untrusted = (open $PROVISIONAL)
    let cases: SuiteCases = ($suiteRaw.cases | each {|case| {
        type: $case.type
        id: $case.id
        question: $case.question
        uri: $case.uri
        needles: ($case | get -o needles | default [])
        alternateUris: ($case | get -o alternateUris | default [])
    }})
    let newIds: Ids = (open $NEW_CASES | get id)
    let baseline: ReportFile = (open $REPORT)
    if $review.schema != "canonical-primary-review/v1" {
        error make {msg: "unexpected review schema"}
    }
    if $review.suite != "production-recall" {
        error make {msg: $"review suite is ($review.suite), expected production-recall"}
    }
    if $review.runId != $baseline.runId {
        error make {msg: "review and baseline run ids differ"}
    }
    let decisionIds: Ids = ($review.decisions | get id)
    let caseIds: Ids = ($cases | get id)
    let duplicateIds: Ids = ($decisionIds | group-by --to-table | where {|row| ($row.items | length) > 1} | get group)
    let missing: Ids = ($caseIds | where {|id| $id not-in $decisionIds})
    let unknown: Ids = ($decisionIds | where {|id| $id not-in $caseIds})
    if ($review.decisions | length) != $TOTAL {
        error make {msg: $"review has ($review.decisions | length) decisions, expected ($TOTAL)"}
    }
    if not ($duplicateIds | is-empty) {
        error make {msg: $"duplicate decision ids: ($duplicateIds | str join ', ')"}
    }
    if not ($missing | is-empty) {
        error make {msg: $"missing decisions: ($missing | str join ', ')"}
    }
    if not ($unknown | is-empty) {
        error make {msg: $"unknown decisions: ($unknown | str join ', ')"}
    }
    let resolutions: Resolutions = ($review.decisions | each {|decision|
        let case: SuiteCase = ($cases | where {|candidate| $candidate.id == $decision.id} | first)
        resolution-of $decision $case
    })
    let invalid: Resolutions = ($resolutions | where {|row| not $row.valid})
    let unsure: Resolutions = ($resolutions | where {|row| $row.status == "unsure"})
    let unresolved: Resolutions = ($resolutions | where {|row| $row.status not-in ["keep" "replace"]})
    let replacements: Count = ($resolutions | where {|row| $row.newUri != $row.oldUri} | length)
    print $"review: ($resolutions | length) decisions · keep ($resolutions | where status == 'keep' | length) · replace ($replacements) · unsure ($unsure | length)"
    if not ($unsure | is-empty) {
        print $"unresolved (unsure): ($unsure | get id | str join ', ')"
    }
    if not ($invalid | is-empty) {
        print ($invalid | select id status oldUri newUri reason | to json)
        error make {msg: $"validation failed for ($invalid | length) decisions"}
    }
    if not ($unresolved | is-empty) {
        error make {msg: "every case must be keep or replace before the suite can be written"}
    }
    let finalCases: SuiteCases = ($cases | each {|case| final-case $case $newIds $resolutions})
    let proposed: Untrusted = ($suiteRaw
        | update cases $finalCases
        | update name "production-recall"
        | update description "The production recall row: 120 known-answer cases — 59 carried forward and 61 added on 07/12 from source-question cases sampled outside every frozen holdout. The 61 new labels are their source documents, pending later owner adjudication; gates unchanged at 0.6/0.7/0.8/0.85. New cases carry no needles, so evidence and candidate-evidence metrics stay measured on the 59 evidence-bearing legacy cases.")
    if not $apply {
        print "dry run only; pass --apply to write the reviewed suite"
        return
    }
    if ($SUITE | path exists) {
        open --raw $SUITE | save --force $BACKUP
    }
    $proposed | to json | save --force $SUITE
    print $"applied 120 cases; backup: ($BACKUP)"
}
