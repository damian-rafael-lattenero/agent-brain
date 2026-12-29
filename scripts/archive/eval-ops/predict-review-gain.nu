#!/Users/lattenero/.local/bin/nu-nightly
# Predict which reviewed primaries were already inside the baseline top five.

type Decision = record<id: string, currentCanonical: string, status: string, primaryUri: string, note: string>
type Review = record<decisions: list<Decision>>
type ReportCase = record<id: string, finalUris: list<string>>
type Report = record<runId: string, cases: list<ReportCase>>
type Prediction = record<id: string, newPrimaryInTop5: bool, rank: int>

const REVIEW: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/canonical-adjudication-answers.resolved.json"
const REPORT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/canonical-review-source.json"

def rank-of [uris: list<string>, uri: string]: nothing -> int {
    let indexes: list<int> = ($uris | enumerate | where {|row| $row.item == $uri} | get index)
    if ($indexes | is-empty) { 0 } else { ($indexes | first) + 1 }
}

def main []: nothing -> nothing {
    let reviewRaw: string = (open --raw $REVIEW)
    let review: Review = {
        decisions: ($reviewRaw | from json | get decisions | each {|decision| {
            id: $decision.id
            currentCanonical: $decision.currentCanonical
            status: $decision.status
            primaryUri: $decision.primaryUri
            note: $decision.note
        }})
    }
    let reportRaw: string = (open --raw $REPORT)
    let report: Report = {
        runId: ($reportRaw | from json | get runId)
        cases: ($reportRaw | from json | get cases | each {|case| {
            id: $case.id
            finalUris: ($case.trace.final | get uri)
        }})
    }
    let predictions: list<Prediction> = ($review.decisions | where status == replace | each {|decision|
        let reportCase: ReportCase = ($report.cases | where {|case| $case.id == $decision.id} | first)
        let rank: int = (rank-of $reportCase.finalUris $decision.primaryUri)
        {
            id: $decision.id
            newPrimaryInTop5: ($rank > 0)
            rank: $rank
        }
    })
    print ($predictions | to json)
}
