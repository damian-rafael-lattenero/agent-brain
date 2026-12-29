#!/Users/lattenero/.local/bin/nu-nightly
# Derive a resolved review from the owner's answers: the two cases whose chosen
# primary lacks a required needle stay on their current canonical.

type Decision = record<id: string, question: string, currentCanonical: string, status: string, primaryUri: string, note: string>
type Review = record<schema: string, suite: string, runId: string, decisions: list<Decision>>

const SOURCE: path = "/Users/lattenero/Downloads/canonical-adjudication-answers-2026-12-05T04-59-51-851Z.json"
const OUT: path = "/Users/lattenero/.zcode/workspace/2daeb249-e6f5-429d-884b-d7625cdde647/canonical-adjudication-answers.resolved.json"
const KEPT: list<string> = ["hybrid-citations-paraphrase", "quarantine-reasons-paraphrase"]

def main []: nothing -> nothing {
    let source: Review = (open --raw $SOURCE | from json)
    let resolved: Review = ($source | update decisions ($source.decisions | each {|decision|
        if $decision.id in $KEPT {
            $decision | update status keep | update primaryUri $decision.currentCanonical
        } else {
            $decision
        }
    }))
    $resolved | to json | save --force $OUT
    print $"resolved review: ($OUT)"
}
