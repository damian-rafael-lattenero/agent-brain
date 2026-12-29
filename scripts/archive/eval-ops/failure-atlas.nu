#!/Users/lattenero/.local/bin/nu-nightly
# Failure atlas: classify every canonical miss from a stored eval report's own
# RetrievalTrace. Never-fused means the legs never proposed the document;
# fused-not-selected means the chunk pool had it and DocumentSelection lost it;
# label means the top five carries the evidence under an unaccepted URI.
# Read-only: this answers WHICH lever to pull before any code is touched.
type Uris = list<string>
type Hit = record<uri: string, rank: int>
type Hits = list<Hit>
type Leg = record<hits: Hits>
type Legs = list<Leg>
type Trace = record<final: Hits, fused: Hits, legs: Legs>
type EvalCase = record<id: string, supportRank: int, trace: Trace>
type EvalCaseList = list<EvalCase>
type EvalCases = EvalCaseList
type Report = EvalCaseList
type SuiteSpec = record<id: string, uri: string, alternateUris: Uris>
type Suite = list<SuiteSpec>
type AtlasRow = record<id: string, class: string, fused: int, leg: int, answer: bool, support: int, dupes: int, top: string>
const SUITE: path = "/Users/lattenero/Projects/agent-brain/evals/suites/production-recall.json"

def rank-of [uris: Uris, want: string]: nothing -> int {
    let found: list<int> = ($uris | enumerate | where {|r| $r.item == $want } | each {|r| $r.index + 1 })
    if ($found | is-empty) { 0 } else { $found | first }
}

def best-leg [legs: Legs, want: string]: nothing -> int {
    let ranks: list<int> = ($legs | each {|leg| $leg.hits | where {|h| $h.uri == $want } | each {|h| $h.rank } } | flatten)
    if ($ranks | is-empty) { 0 } else { $ranks | math min }
}

def row-for [case: EvalCase, spec: SuiteSpec]: nothing -> AtlasRow {
    let expected: string = $spec.uri
    let accepted: Uris = ([$expected] ++ ($spec.alternateUris? | default []))
    let finalUris: Uris = ($case.trace?.final? | default [] | each {|h| $h.uri })
    let fusedUris: Uris = ($case.trace?.fused? | default [] | each {|h| $h.uri })
    let fused: int = (rank-of $fusedUris $expected)
    let leg: int = (best-leg ($case.trace?.legs? | default []) $expected)
    let hit: bool = ((rank-of $finalUris $expected) > 0)
    let answer: bool = ($accepted | any {|want| (rank-of $finalUris $want) > 0 })
    let support: int = ($case.supportRank? | default 0)
    let labelOnly: bool = ((not $answer) and $support > 0 and $support <= 5)
    let modes: list<record<class: string, when: bool>> = [
        {class: "hit", when: $hit}
        {class: "answered-alternate", when: $answer}
        {class: "label", when: $labelOnly}
        {class: "fused-not-selected", when: ($fused > 0)}
        {class: "in-leg-not-fused", when: ($leg > 0)}
        {class: "absent", when: true}
    ]
    let class: string = ($modes | where {|m| $m.when } | first | get class)
    let dupes: int = (($finalUris | length) - ($finalUris | uniq | length))
    let top: string = ($finalUris | first | default "" | path basename)
    {id: $case.id, class: $class, fused: $fused, leg: $leg, answer: $answer, support: $support, dupes: $dupes, top: $top}
}

def main [...reports: path]: nothing -> nothing {
    let suite: Suite = (open --raw $SUITE | from json | get cases)
    for report in $reports {
        let data: Report = (open --raw $report | from json | get cases)
        let rows: list<AtlasRow> = ($suite | each {|spec|
            let found: EvalCases = ($data | where {|c| $c.id == $spec.id })
            if ($found | is-empty) {
                {id: $spec.id, class: "no-data", fused: 0, leg: 0, answer: false, support: 0, dupes: 0, top: ""}
            } else {
                row-for ($found | first) $spec
            }
        })
        print $"== ($report | path basename)"
        print ($rows | group-by class | transpose class rows | each {|g| $"($g.class): ($g.rows | length)" } | str join " · ")
        print ($rows | where {|r| $r.class != "hit" } | select id class fused leg answer support dupes top | table -e)
    }
}
