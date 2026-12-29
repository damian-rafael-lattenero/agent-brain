#!/usr/bin/env nu

# Audits every answer-bearing RAG eval case: every canonical and alternate URI
# must resolve to a real document and own every declared needle. The full JSON
# is the machine receipt; only failed expectations enter the human review file.
# Every step logs what it is doing.

const SUITES: path = "/Users/lattenero/Projects/agent-brain/evals/suites"
const PROJECTS: path = "/Users/lattenero/Projects"
const FIXTURES: path = "/Users/lattenero/Projects/agent-brain/core/src/main/resources/eval/corpus"
const FP_NOTES: path = "/Users/lattenero/Projects/fp-kb/notes"
const WS: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647"
const REPORT: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/rag-label-audit.json"
const REVIEW: string = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/rag-label-review.md"

type Expected = record<suite: string, kind: string, caseId: string, question: string, uri: string, needles: list<string>, alternate: bool>
type Expectations = list<Expected>
type AuditRow = record<suite: string, kind: string, caseId: string, question: string, uri: string, alternate: bool, exists: bool, missing: list<string>, resolvedPath: string>
type AuditRows = list<AuditRow>
type Summary = record<suite: string, expectations: int, failed: int>
type Summaries = list<Summary>
type Result = record<expectations: int, failed: int, rows: AuditRows>
type SuiteMeta = record<kind: string>

def resolve [uri: string]: nothing -> string {
    let candidates: list<string> = [
        $uri
        (($PROJECTS | into string) + $uri)
        (($FIXTURES | into string) + $uri)
        (($FP_NOTES | into string) + $uri)
    ]
    let existing: list<string> = ($candidates | where {|candidate| $candidate | path exists })
    if ($existing | is-empty) { $uri } else { $existing | first }
}

def expectedOf [suite: string, path: path]: nothing -> Expectations {
    let parsed: SuiteMeta = (open --raw $path | from json)
    $parsed.cases
        | where {|case| ($case.question? != null) and ($case.uri? != null) }
        | each {|case|
            let alternates: list<string> = ($case.alternateUris? | default [])
            ([$case.uri] ++ $alternates) | each {|uri|
                {
                    suite: $suite,
                    kind: $parsed.kind,
                    caseId: $case.id,
                    question: $case.question,
                    uri: $uri,
                    needles: ($case.needles? | default []),
                    alternate: ($uri != $case.uri),
                }
            }
        }
        | flatten
}

def auditOne [expected: Expected]: nothing -> AuditRow {
    let resolvedPath: string = (resolve $expected.uri)
    let exists: bool = ($resolvedPath | path exists)
    let text: string = (if $exists { open --raw $resolvedPath } else { "" })
    let normalized: string = ($text | str lowercase | str replace --regex '\s+' " " | lines | str join " " | str trim)
    let missing: list<string> = if $expected.kind == "grounded" {
        let supported: bool = ($expected.needles | any {|needle| $normalized | str contains ($needle | str lowercase) })
        if $supported { [] } else { $expected.needles }
    } else {
        $expected.needles | where {|needle| not ($normalized | str contains ($needle | str lowercase)) }
    }
    {
        suite: $expected.suite,
        kind: $expected.kind,
        caseId: $expected.caseId,
        question: $expected.question,
        uri: $expected.uri,
        alternate: $expected.alternate,
        exists: $exists,
        missing: $missing,
        resolvedPath: $resolvedPath,
    }
}

def main []: nothing -> nothing {
    print "[1/5] discovering every suite"
    let paths: list<path> = (glob ($SUITES | path join "*.json") | sort)
    print $"      suites=($paths | length)"

    print "[2/5] expanding canonical and alternate expectations"
    let expected: Expectations = ($paths | each {|path|
        let suiteName: string = ($path | path basename | str replace ".json" "")
        expectedOf $suiteName $path
    } | flatten)
    print $"      expectations=($expected | length)"

    print "[3/5] checking source existence and every needle"
    let rows: AuditRows = ($expected | each {|row| auditOne $row })
    let failed: AuditRows = ($rows | where {|row| (not $row.exists) or ($row.missing | is-not-empty) })
    let result: Result = {expectations: ($rows | length), failed: ($failed | length), rows: $rows}
    $result | to json | save --force $REPORT

    print "[4/5] writing the human review file for failed expectations"
    let reviewLines: list<string> = if ($failed | is-empty) {
        ["# RAG label review", "", "No failed source or needle expectations. Nothing requires adjudication."]
    } else {
        ["# RAG label review", "", "For each item answer `yes`, `no`, or `unsure` after `Verdict:`.", ""] ++ (
            $failed | enumerate | each {|pair|
                let row: AuditRow = $pair.item
                [
                    $"## ($pair.index + 1). ($row.suite) / ($row.caseId)"
                    ""
                    $"Question: ($row.question)"
                    $"Expected source: ($row.uri)"
                    $"Resolved path: ($row.resolvedPath)"
                    $"Exists: ($row.exists)"
                    $"Missing needles: ($row.missing | str join ', ')"
                    $"Alternate: ($row.alternate)"
                    "Verdict:"
                    ""
                ]
            } | flatten
        )
    }
    $reviewLines | str join "\n" | save --force $REVIEW

    print "[5/5] summarizing by suite"
    let summaries: Summaries = ($rows | group-by suite | transpose suite suiteRows | each {|group|
        let failedCount: int = ($group.suiteRows | where {|row| (not $row.exists) or ($row.missing | is-not-empty) } | length)
        {suite: $group.suite, expectations: ($group.suiteRows | length), failed: $failedCount}
    })
    print ($summaries | to md)
    print $"total=($rows | length) failed=($failed | length)"
    print $"review=($REVIEW)"
}
