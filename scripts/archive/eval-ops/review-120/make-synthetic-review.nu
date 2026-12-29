#!/usr/bin/env nu
# Build a keep-everything review from the provisional suite and baseline run.
# Used only to exercise the decision applier without touching the real suite.
# aliases: strict

type Id = string
type Uri = string
type Question = string
type Text = string
type FilePath = path
type Decision = record<id: Id, question: Question, currentCanonical: Uri, status: Text, primaryUri: Uri, note: Text>
type Decisions = list<Decision>
type Review = record<schema: Text, suite: Text, runId: Id, decisions: Decisions>
# boundary: the provisional suite and baseline report are trusted local JSON; only the named fields are read.
type Untrusted = any

const SUITE: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/provisional-120.json"
const REPORT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/runs/baseline-report.json"
const OUT: FilePath = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/review-120/synthetic-review.json"

def main []: nothing -> nothing {
    let suiteRaw: Untrusted = (open $SUITE)
    let report: Untrusted = (open $REPORT)
    let decisions: Decisions = ($suiteRaw.cases | each {|case| {
        id: $case.id
        question: $case.question
        currentCanonical: $case.uri
        status: "keep"
        primaryUri: $case.uri
        note: ""
    }})
    let review: Review = {
        schema: "canonical-primary-review/v1"
        suite: "production-recall"
        runId: $report.runId
        decisions: $decisions
    }
    $review | to json | save --force $OUT
    print $"synthetic review: ($decisions | length) keep decisions"
    print $OUT
}
