#!/Users/lattenero/.local/bin/nu-nightly
# Read-only label audit: classify every canonical miss from one eval report.
# A case whose evidence is in the top five but whose URI is not in the case's
# expectation set is a missing alternate, not a retrieval miss.
const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"

def main [report: path]: nothing -> nothing {
    let data: record = (open --raw $report | from json)
    let suite: record = (open --raw $SUITE | from json)
    let missed: list<record> = ($data.cases | where {|case| ($case.answerAtK? | default false) == false } | each {|case|
        let spec: record = ($suite.cases | where {|row| $row.id == $case.id } | first)
        let rank: int = ($case.supportRank? | default 0)
        let final: list = ($case.trace?.final? | default [])
        let evidenceUri: string = if $rank > 0 and ($final | length) >= $rank {
            ($final | get ($rank - 1) | get uri)
        } else {
            ""
        }
        let alternates: list<string> = ($spec.alternateUris | default [])
        {
            id: $case.id
            canonical: ($case.expectedUri? | default "")
            supported: ($case.supportedAtK? | default false)
            evidence_uri: $evidenceUri
            already_alternate: ($alternates | any {|uri| $uri == $evidenceUri })
            needles: ($spec.needles | str join ", ")
        }
    })
    print "All canonical misses:"
    $missed | select id canonical supported evidence_uri needles | table -e
    print ""
    print "Missing alternates (evidence in top 5, URI not in the expectation set):"
    $missed | where {|row| $row.supported and (not $row.already_alternate) } | select id canonical evidence_uri needles | table -e
    print ""
    print "True retrieval misses (no evidence in top 5):"
    $missed | where {|row| not $row.supported } | select id canonical needles | table -e
}
