#!/Users/lattenero/.local/bin/nu-nightly
# Validate and apply the owner's canonical-primary review to production-recall.
# Dry-run by default. A replacement must be a reviewed candidate, exist on disk,
# and own every needle; the old canonical becomes an accepted alternate.

type Decision = record<id: string, currentCanonical: string, status: string, primaryUri: string, note: string>
type Review = record<schema: string, suite: string, runId: string, decisions: list<Decision>>
type ReportCase = record<id: string, finalUris: list<string>>
type Report = record<runId: string, cases: list<ReportCase>>
type SuiteCase = record<type: string, id: string, question: string, uri: string, needles: list<string>, alternateUris: list<string>>
type Suite = record<name: string, cases: list<SuiteCase>>
type Outcome = record<id: string, status: string, oldUri: string, newUri: string, candidateValid: bool, fileExists: bool, canonicalOwnsNeedles: bool, alternatesOwnNeedles: bool>

const REVIEW: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/canonical-adjudication-answers.resolved.json"
const REPORT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/canonical-review-source.json"
const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"
const BACKUP: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/production-recall.pre-canonical-review.json"

def owns-needles [uri: string, needles: list<string>]: nothing -> bool {
    if not ($uri | path exists) { return false }
    let text: string = (open --raw $uri | str lowercase)
    $needles | all {|needle| $text | str contains ($needle | str lowercase)}
}

def candidates-for [case: SuiteCase, reportCase: ReportCase]: nothing -> list<string> {
    let finalUris: list<string> = $reportCase.finalUris
    ([$case.uri] ++ $case.alternateUris ++ $finalUris | uniq)
}

def main [--apply]: nothing -> nothing {
    let review: Review = (open --raw $REVIEW | from json)
    let suiteName: string = (open --raw $SUITE | from json | get name)
    let suiteCases: list<SuiteCase> = (open --raw $SUITE | from json | get cases)
    let reportRaw: string = (open --raw $REPORT)
    let report: Report = {
        runId: ($reportRaw | from json | get runId)
        cases: ($reportRaw | from json | get cases | each {|case| {
            id: $case.id
            finalUris: ($case.trace.final | get uri)
        }})
    }
    if $review.schema != "canonical-primary-review/v1" { error make {msg: "unexpected review schema"} }
    if $review.suite != $suiteName { error make {msg: $"review suite ($review.suite) does not match ($suiteName)"} }
    if $review.runId != $report.runId { error make {msg: "review and report run ids differ"} }

    let outcomes: list<Outcome> = ($review.decisions | each {|decision|
        let case: SuiteCase = ($suiteCases | where {|c| $c.id == $decision.id} | first)
        let reportCase: ReportCase = ($report.cases | where {|c| $c.id == $decision.id} | first)
        if $decision.currentCanonical != $case.uri {
            error make {msg: $"($decision.id): current canonical changed since review"}
        }
        let replacement: bool = ($decision.status == "replace")
        let allowed: list<string> = (candidates-for $case $reportCase)
        let candidateValid: bool = ((not $replacement) or ($decision.primaryUri in $allowed))
        let fileExists: bool = ((not $replacement) or ($decision.primaryUri | path exists))
        let canonicalOwns: bool = ((not $replacement) or (owns-needles $decision.primaryUri $case.needles))
        let alternates: list<string> = (if $replacement {
            ([$case.uri] ++ ($case.alternateUris | where {|uri| $uri != $decision.primaryUri}) | uniq)
        } else {
            $case.alternateUris
        })
        let alternatesOwn: bool = ($alternates | all {|uri| owns-needles $uri $case.needles})
        {
            id: $case.id
            status: $decision.status
            oldUri: $case.uri
            newUri: (if $replacement { $decision.primaryUri } else { $case.uri })
            candidateValid: $candidateValid
            fileExists: $fileExists
            canonicalOwnsNeedles: $canonicalOwns
            alternatesOwnNeedles: $alternatesOwn
        }
    })

    let failures: list<Outcome> = ($outcomes | where {|o| not ($o.candidateValid and $o.fileExists and $o.canonicalOwnsNeedles and $o.alternatesOwnNeedles)})
    $outcomes | select id status oldUri newUri canonicalOwnsNeedles alternatesOwnNeedles | to json
    print $"reviewed: ($outcomes | length) · replaced: ($outcomes | where status == 'replace' | length) · kept: ($outcomes | where status == 'keep' | length)"
    if not ($failures | is-empty) {
        print ($failures | to json)
        print -e $"validation failed for: ($failures | get id | str join ', ')"
        exit 1
    }
    if not $apply {
        print "dry run only; pass --apply to write the reviewed suite"
        return
    }
    open --raw $SUITE | save --force $BACKUP
    open $SUITE | update cases ($suiteCases | each {|case|
        let decisions: list<Decision> = ($review.decisions | where {|d| $d.id == $case.id})
        if ($decisions | is-empty) {
            $case
        } else {
            let decision: Decision = ($decisions | first)
            if $decision.status == "replace" {
                let alternates: list<string> = ([$case.uri] ++ ($case.alternateUris | where {|uri| $uri != $decision.primaryUri}) | uniq)
                $case | update uri $decision.primaryUri | update alternateUris $alternates
            } else {
                $case
            }
        }
    }) | to json | save --force $SUITE
    print $"applied; backup: ($BACKUP)"
}
